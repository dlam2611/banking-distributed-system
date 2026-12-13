package repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Ghi/đọc log thao tác admin ({@code admin_audit_logs}, chỉ trên coordinator).
 *
 * <p>{@link #insert(Connection, String, String, String, String, String, String, String)} chạy trong
 * transaction của service (cùng transaction với thao tác ghi dữ liệu + outbox).</p>
 * <p>{@link #findRecent(int)} không ném exception: bảng thiếu → danh sách rỗng.</p>
 */
public class AdminAuditRepository {

    private static final int DEFAULT_LIMIT = 100;

    /** Đã kiểm tra sự tồn tại của bảng audit trên node hiện tại chưa. */
    private static volatile String auditTableNodeKey = null;
    private static volatile boolean auditTableAvailable = false;

    private static boolean tableAvailable(Connection conn) {
        // Cache phải theo NODE (coordinator hay standby) vì chỉ coordinator có bảng audit.
        String key;
        try {
            key = conn.getMetaData().getURL();
        } catch (SQLException e) {
            key = "";
        }
        if (key != null && key.equals(auditTableNodeKey)) {
            return auditTableAvailable;
        }
        try (java.sql.PreparedStatement ps = conn.prepareStatement("SELECT to_regclass('public.admin_audit_logs')");
             java.sql.ResultSet rs = ps.executeQuery()) {
            boolean exists = rs.next() && rs.getString(1) != null;
            auditTableNodeKey = key;
            auditTableAvailable = exists;
            return exists;
        } catch (SQLException e) {
            return true; // không xác định được: để câu INSERT báo lỗi như bình thường
        }
    }

    public void insert(Connection conn, String adminId, String adminUsername, String action,
                       String target, String detail, String status, String clientIp) throws SQLException {
        // Khi admin thao tác trên standby (cụm đang failover) thì bảng audit local không tồn tại:
        // bỏ qua để KHÔNG làm hỏng transaction nghiệp vụ.
        if (!tableAvailable(conn)) {
            System.err.println("[admin-server] (Bỏ qua audit: bảng admin_audit_logs không có trên node đang dùng)");
            return;
        }
        String sql = "INSERT INTO admin_audit_logs (log_id, admin_id, admin_username, action, target, "
                + "detail, status, client_ip, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setString(2, adminId);
            ps.setString(3, adminUsername);
            ps.setString(4, action);
            ps.setString(5, target);
            ps.setString(6, detail);
            ps.setString(7, status);
            ps.setString(8, clientIp);
            ps.executeUpdate();
        }
    }

    public List<Map<String, String>> findRecent(int limit) {
        int safeLimit = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, 1000);
        List<Map<String, String>> rows = new ArrayList<>();

        String sql = "SELECT log_id, admin_id, admin_username, action, target, detail, status, client_ip, created_at "
                + "FROM admin_audit_logs ORDER BY created_at DESC LIMIT ?";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, safeLimit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    row.put("log_id", rs.getString("log_id"));
                    row.put("admin_id", rs.getString("admin_id"));
                    row.put("admin_username", rs.getString("admin_username"));
                    row.put("action", rs.getString("action"));
                    row.put("target", rs.getString("target"));
                    row.put("detail", rs.getString("detail"));
                    row.put("status", rs.getString("status"));
                    row.put("client_ip", rs.getString("client_ip"));
                    Timestamp createdAt = rs.getTimestamp("created_at");
                    row.put("created_at", createdAt != null ? createdAt.toString() : "");
                    rows.add(row);
                }
            }
        } catch (SQLException e) {
            System.err.println("[AdminAuditRepository] (Không đọc được admin_audit_logs: " + e.getMessage() + ")");
        }
        return rows;
    }
}
