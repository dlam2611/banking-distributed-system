package service;

import repository.DBConnection;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Quản lý session đăng nhập của khách hàng.
 *
 * Session được lưu ở HAI nơi:
 *  - Cache RAM (nhanh, dùng cho mọi request bình thường).
 *  - Bảng `sessions` trên DB coordinator (dùng chung cho TẤT CẢ Bank Server) → khi một
 *    server chết, các server còn lại vẫn xác thực được token của người dùng (không bị đăng xuất).
 *
 * Nếu DB không truy cập được, hệ thống tự động fallback về cache RAM (không làm sập đăng nhập).
 */
public class SessionManager {

    private static final SessionManager INSTANCE = new SessionManager();
    private static final int DEFAULT_TIMEOUT_MINUTES = 30;
    private static final long DB_SYNC_INTERVAL_SECONDS = 60;

    private static final String CREATE_TABLE_SQL =
            "CREATE TABLE IF NOT EXISTS sessions (" +
            " token VARCHAR(64) PRIMARY KEY," +
            " account_id VARCHAR(20) NOT NULL," +
            " created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP," +
            " expires_at TIMESTAMP NOT NULL)";

    private final Map<String, ClientSessionInfo> sessions = new ConcurrentHashMap<>();

    private SessionManager() {
        ensureSchema();
    }

    public static SessionManager getInstance() {
        return INSTANCE;
    }

    public static class ClientSessionInfo {
        private final String token;
        private final String accountId;
        private final LocalDateTime createdAt;
        private volatile LocalDateTime expiresAt;
        private volatile LocalDateTime lastDbSync;

        public ClientSessionInfo(String token, String accountId, int timeoutMinutes) {
            this.token = token;
            this.accountId = accountId;
            this.createdAt = LocalDateTime.now();
            this.expiresAt = this.createdAt.plusMinutes(timeoutMinutes);
            this.lastDbSync = this.createdAt;
        }

        public String getToken() { return token; }
        public String getAccountId() { return accountId; }
        public boolean isExpired() { return LocalDateTime.now().isAfter(expiresAt); }
        public void refresh(int timeoutMinutes) { this.expiresAt = LocalDateTime.now().plusMinutes(timeoutMinutes); }
        public boolean needDbSync() {
            return lastDbSync == null || lastDbSync.plusSeconds(DB_SYNC_INTERVAL_SECONDS).isBefore(LocalDateTime.now());
        }
        public void markDbSynced() { this.lastDbSync = LocalDateTime.now(); }
    }

    // ------------------------------------------------------------------ tao schema
    private void ensureSchema() {
        try (Connection conn = DBConnection.getConnection();
             Statement st = conn.createStatement()) {
            st.execute(CREATE_TABLE_SQL);
            st.execute("CREATE INDEX IF NOT EXISTS idx_sessions_expires ON sessions (expires_at)");
        } catch (Exception e) {
            System.err.println("[Session] Không tạo được bảng sessions (sẽ dùng cache RAM): " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ API
    public String createSession(String accountId) {
        if (accountId == null || accountId.trim().isEmpty()) {
            return null;
        }
        String cleanAccount = accountId.trim();
        String token = UUID.randomUUID().toString().replace("-", "");
        ClientSessionInfo info = new ClientSessionInfo(token, cleanAccount, DEFAULT_TIMEOUT_MINUTES);

        sessions.put(token, info);
        persistNewSession(info);
        return token;
    }

    public boolean validateSession(String token, String accountId) {
        if (token == null || token.trim().isEmpty() || accountId == null || accountId.trim().isEmpty()) {
            return false;
        }
        String cleanToken = token.trim();
        String cleanAccount = accountId.trim();

        ClientSessionInfo info = sessions.get(cleanToken);
        if (info != null) {
            if (info.isExpired()) {
                sessions.remove(cleanToken);
                deleteSession(cleanToken);
                return false;
            }
            if (!info.getAccountId().equalsIgnoreCase(cleanAccount)) {
                return false;
            }
            info.refresh(DEFAULT_TIMEOUT_MINUTES);
            if (info.needDbSync()) {
                syncExpiry(cleanToken, info.expiresAt);
                info.markDbSynced();
            }
            return true;
        }

        // Cache RAM khong co (server vua restart / request roi sang server khac) -> doc DB dung chung
        ClientSessionInfo fromDb = loadSessionFromDb(cleanToken);
        if (fromDb == null) {
            return false;
        }
        if (fromDb.isExpired() || !fromDb.getAccountId().equalsIgnoreCase(cleanAccount)) {
            return false;
        }
        fromDb.refresh(DEFAULT_TIMEOUT_MINUTES);
        fromDb.markDbSynced();
        sessions.put(cleanToken, fromDb);
        syncExpiry(cleanToken, fromDb.expiresAt);
        return true;
    }

    public void invalidate(String token) {
        if (token == null) {
            return;
        }
        String cleanToken = token.trim();
        sessions.remove(cleanToken);
        deleteSession(cleanToken);
    }

    /** Don session het han (goi luc khoi dong server). */
    public void cleanupExpired() {
        LocalDateTime now = LocalDateTime.now();
        sessions.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt));
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM sessions WHERE expires_at < NOW()")) {
            int removed = ps.executeUpdate();
            if (removed > 0) {
                System.out.println("[Session] Đã dọn " + removed + " session hết hạn trong DB.");
            }
        } catch (Exception e) {
            System.err.println("[Session] Không dọn được session hết hạn: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ DB helpers
    private void persistNewSession(ClientSessionInfo info) {
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO sessions (token, account_id, expires_at) VALUES (?, ?, ?) " +
                     "ON CONFLICT (token) DO UPDATE SET expires_at = EXCLUDED.expires_at")) {
            ps.setString(1, info.getToken());
            ps.setString(2, info.getAccountId());
            ps.setTimestamp(3, Timestamp.valueOf(info.expiresAt));
            ps.executeUpdate();
        } catch (Exception e) {
            System.err.println("[Session] Không lưu được session vào DB (chỉ dùng RAM): " + e.getMessage());
        }
    }

    private ClientSessionInfo loadSessionFromDb(String token) {
        String sql = "SELECT account_id, expires_at FROM sessions WHERE token = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, token);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Timestamp ts = rs.getTimestamp("expires_at");
                    ClientSessionInfo info = new ClientSessionInfo(token, rs.getString("account_id"), DEFAULT_TIMEOUT_MINUTES);
                    if (ts != null) {
                        // Ghi đè thời điểm hết hạn đúng theo DB
                        LocalDateTime expires = ts.toLocalDateTime();
                        info.refresh(DEFAULT_TIMEOUT_MINUTES);
                        if (expires.isBefore(info.expiresAt)) {
                            // giữ nguyên hạn DB (có thể ngắn hơn) bằng cách set qua phản chiếu thời gian còn lại
                            long minutes = java.time.Duration.between(LocalDateTime.now(), expires).toMinutes();
                            info.refresh((int) Math.max(1, minutes));
                        }
                    }
                    return info;
                }
            }
        } catch (Exception e) {
            System.err.println("[Session] Không đọc được session từ DB: " + e.getMessage());
        }
        return null;
    }

    private void syncExpiry(String token, LocalDateTime expiresAt) {
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE sessions SET expires_at = ? WHERE token = ?")) {
            ps.setTimestamp(1, Timestamp.valueOf(expiresAt));
            ps.setString(2, token);
            ps.executeUpdate();
        } catch (Exception ignored) {
        }
    }

    private void deleteSession(String token) {
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM sessions WHERE token = ?")) {
            ps.setString(1, token);
            ps.executeUpdate();
        } catch (Exception ignored) {
        }
    }
}
