package repository;

import dto.admin.AdminAccountQueryDTO;
import model.Account;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Truy cập bảng {@code accounts} (đọc trên coordinator, ghi trong transaction do service mở).
 *
 * <p>Quy ước: các method nhận {@link Connection} sẽ chạy trong transaction của caller;
 * các method đọc không nhận connection sẽ tự mở connection từ {@link AdminDB} và đóng lại.</p>
 */
public class AdminAccountRepository {

    /** Định tuyến coordinator/standby theo cụm của tài khoản (dùng khi một cụm đang failover). */
    private static final AdminConnectionRouter ROUTER = new AdminConnectionRouter();

    private static final String SELECT_COLUMNS =
            "account_id, full_name, cccd, phone, password, pin, balance, status, created_at, "
                    + "failed_pin_attempts, pin_locked_until, failed_login_attempts, login_locked_until";

    /** Whitelist cột được phép sắp xếp (chống SQL injection vì ORDER BY không bind tham số được). */
    private static final Map<String, String> ALLOWED_SORT_COLUMNS = buildAllowedSortColumns();

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 500;

    // ============================ đọc dữ liệu ============================

    public List<Account> search(AdminAccountQueryDTO query) throws SQLException {
        AdminAccountQueryDTO q = query != null ? query : new AdminAccountQueryDTO();
        List<Object> params = new ArrayList<>();
        String where = buildWhere(q, params);

        String sortColumn = ALLOWED_SORT_COLUMNS.getOrDefault(
                q.getSortBy() != null ? q.getSortBy().trim().toLowerCase(Locale.ROOT) : "created_at",
                "created_at");
        String sortDir = "ASC".equalsIgnoreCase(q.getSortDir()) ? "ASC" : "DESC";
        int page = normalizePage(q.getPage());
        int pageSize = normalizePageSize(q.getPageSize());

        String sql = "SELECT " + SELECT_COLUMNS + " FROM accounts" + where
                + " ORDER BY " + sortColumn + " " + sortDir + " LIMIT ? OFFSET ?";

        List<Account> accounts = new ArrayList<>();
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            int index = bindAll(ps, params, 1);
            ps.setInt(index++, pageSize);
            ps.setInt(index, (page - 1) * pageSize);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    accounts.add(mapRow(rs));
                }
            }
        }
        return accounts;
    }

    public int count(AdminAccountQueryDTO query) throws SQLException {
        AdminAccountQueryDTO q = query != null ? query : new AdminAccountQueryDTO();
        List<Object> params = new ArrayList<>();
        String where = buildWhere(q, params);

        String sql = "SELECT COUNT(*) FROM accounts" + where;
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            bindAll(ps, params, 1);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
            }
        }
        return 0;
    }

    public Account findById(String accountId) throws SQLException {
        String sql = "SELECT " + SELECT_COLUMNS + " FROM accounts WHERE account_id = ?";
        // Failover: cụm chứa tài khoản đang lỗi primary -> đọc từ standby
        try (Connection conn = ROUTER.forAccount(accountId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapRow(rs);
                }
            }
        }
        return null;
    }

    public boolean existsById(String accountId) throws SQLException {
        return existsByColumn("account_id", accountId);
    }

    public boolean existsByCccd(String cccd) throws SQLException {
        return existsByColumn("cccd", cccd);
    }

    public boolean existsByPhone(String phone) throws SQLException {
        return existsByColumn("phone", phone);
    }

    public BigDecimal getBalance(Connection conn, String accountId) throws SQLException {
        String sql = "SELECT balance FROM accounts WHERE account_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    BigDecimal balance = rs.getBigDecimal("balance");
                    return balance != null ? balance : BigDecimal.ZERO;
                }
            }
        }
        return null;
    }

    public List<Account> findAll() throws SQLException {
        List<Account> accounts = new ArrayList<>();
        String sql = "SELECT " + SELECT_COLUMNS + " FROM accounts ORDER BY created_at DESC";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                accounts.add(mapRow(rs));
            }
        }
        return accounts;
    }

    // ============================ ghi dữ liệu (connection của caller) ============================

    public boolean insert(Connection conn, Account account) throws SQLException {
        String sql = "INSERT INTO accounts (account_id, full_name, cccd, phone, password, pin, balance, status, "
                + "created_at, failed_pin_attempts, pin_locked_until, failed_login_attempts, login_locked_until) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, account.getAccountId());
            ps.setString(2, account.getFullName());
            ps.setString(3, account.getCccd());
            ps.setString(4, account.getPhone());
            ps.setString(5, account.getPassword());
            ps.setString(6, account.getPin());
            ps.setBigDecimal(7, account.getBalance() != null ? account.getBalance() : BigDecimal.ZERO);
            ps.setString(8, account.getStatus() != null ? account.getStatus() : "ACTIVE");
            ps.setTimestamp(9, Timestamp.valueOf(account.getCreatedAt() != null
                    ? account.getCreatedAt() : LocalDateTime.now()));
            ps.setInt(10, account.getFailedPinAttempts());
            if (account.getPinLockedUntil() != null) {
                ps.setTimestamp(11, Timestamp.valueOf(account.getPinLockedUntil()));
            } else {
                ps.setNull(11, java.sql.Types.TIMESTAMP);
            }
            ps.setInt(12, account.getFailedLoginAttempts());
            if (account.getLoginLockedUntil() != null) {
                ps.setTimestamp(13, Timestamp.valueOf(account.getLoginLockedUntil()));
            } else {
                ps.setNull(13, java.sql.Types.TIMESTAMP);
            }
            return ps.executeUpdate() > 0;
        }
    }

    public boolean updateProfile(Connection conn, String accountId, String fullName, String cccd, String phone)
            throws SQLException {
        String sql = "UPDATE accounts SET full_name = ?, cccd = ?, phone = ? WHERE account_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, fullName);
            ps.setString(2, cccd);
            ps.setString(3, phone);
            ps.setString(4, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Cập nhật trạng thái tài khoản. Khi chuyển về ACTIVE: reset toàn bộ bộ đếm + mốc khóa
     * PIN/đăng nhập (giống hành vi cũ của AdminService).
     */
    public boolean updateStatus(Connection conn, String accountId, String status) throws SQLException {
        String normalized = status != null ? status.trim().toUpperCase(Locale.ROOT) : "";
        String sql;
        if ("ACTIVE".equals(normalized)) {
            sql = "UPDATE accounts SET status = ?, failed_pin_attempts = 0, pin_locked_until = NULL, "
                    + "failed_login_attempts = 0, login_locked_until = NULL WHERE account_id = ?";
        } else {
            sql = "UPDATE accounts SET status = ? WHERE account_id = ?";
        }
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, normalized);
            ps.setString(2, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean updatePin(Connection conn, String accountId, String pinHash) throws SQLException {
        String sql = "UPDATE accounts SET pin = ?, failed_pin_attempts = 0, pin_locked_until = NULL WHERE account_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, pinHash);
            ps.setString(2, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean resetPinLock(Connection conn, String accountId) throws SQLException {
        String sql = "UPDATE accounts SET failed_pin_attempts = 0, pin_locked_until = NULL WHERE account_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean resetLoginLock(Connection conn, String accountId) throws SQLException {
        String sql = "UPDATE accounts SET failed_login_attempts = 0, login_locked_until = NULL WHERE account_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Cộng/trừ số dư. Không cho số dư âm: câu UPDATE có điều kiện {@code balance + delta >= 0}.
     *
     * @return true nếu đã cập nhật 1 dòng, false nếu tài khoản không tồn tại hoặc số dư không đủ.
     */
    public boolean adjustBalance(Connection conn, String accountId, BigDecimal delta) throws SQLException {
        String sql = "UPDATE accounts SET balance = balance + ? WHERE account_id = ? AND balance + ? >= 0";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            BigDecimal amount = delta != null ? delta : BigDecimal.ZERO;
            ps.setBigDecimal(1, amount);
            ps.setString(2, accountId);
            ps.setBigDecimal(3, amount);
            return ps.executeUpdate() > 0;
        }
    }

    // ============================ đếm (không ném exception) ============================

    public int countAll() {
        return countByStatus(null);
    }

    public int countByStatus(String status) {
        boolean filterStatus = status != null && !status.trim().isEmpty();
        String sql = "SELECT COUNT(*) FROM accounts" + (filterStatus ? " WHERE status = ?" : "");
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (filterStatus) {
                ps.setString(1, status.trim().toUpperCase(Locale.ROOT));
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
            }
        } catch (SQLException e) {
            System.err.println("[AdminAccountRepository] (Lỗi đếm tài khoản: " + e.getMessage() + ")");
        }
        return 0;
    }

    // ============================ helpers ============================

    private boolean existsByColumn(String column, String value) throws SQLException {
        String sql = "SELECT 1 FROM accounts WHERE " + column + " = ? LIMIT 1";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, value);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private String buildWhere(AdminAccountQueryDTO q, List<Object> params) {
        StringBuilder sb = new StringBuilder(" WHERE 1=1");

        String keyword = trimToNull(q.getKeyword());
        if (keyword != null) {
            sb.append(" AND (account_id ILIKE ? OR full_name ILIKE ? OR cccd ILIKE ? OR phone ILIKE ?)");
            String like = "%" + keyword + "%";
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }

        String status = trimToNull(q.getStatus());
        if (status != null) {
            sb.append(" AND status = ?");
            params.add(status.toUpperCase(Locale.ROOT));
        }

        return sb.toString();
    }

    private int bindAll(PreparedStatement ps, List<Object> params, int startIndex) throws SQLException {
        int index = startIndex;
        for (Object param : params) {
            if (param == null) {
                ps.setObject(index++, null);
            } else if (param instanceof BigDecimal value) {
                ps.setBigDecimal(index++, value);
            } else if (param instanceof Timestamp value) {
                ps.setTimestamp(index++, value);
            } else if (param instanceof Integer value) {
                ps.setInt(index++, value);
            } else {
                ps.setString(index++, String.valueOf(param));
            }
        }
        return index;
    }

    private int normalizePage(int page) {
        return Math.max(page, 1);
    }

    private int normalizePageSize(int pageSize) {
        if (pageSize <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(pageSize, MAX_PAGE_SIZE);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Map<String, String> buildAllowedSortColumns() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("account_id", "account_id");
        map.put("full_name", "full_name");
        map.put("balance", "balance");
        map.put("status", "status");
        map.put("created_at", "created_at");
        return map;
    }

    private Account mapRow(ResultSet rs) throws SQLException {
        Timestamp ts = rs.getTimestamp("created_at");
        Account account = new Account(
                rs.getString("account_id"),
                rs.getString("full_name"),
                rs.getString("cccd"),
                rs.getString("phone"),
                rs.getString("password"),
                rs.getString("pin"),
                rs.getBigDecimal("balance"),
                rs.getString("status"),
                ts != null ? ts.toLocalDateTime() : LocalDateTime.now()
        );

        // Các cột mở rộng có thể chưa tồn tại ở volume cũ → bỏ qua nếu thiếu
        try {
            account.setFailedPinAttempts(rs.getInt("failed_pin_attempts"));
            Timestamp pinLock = rs.getTimestamp("pin_locked_until");
            if (pinLock != null) {
                account.setPinLockedUntil(pinLock.toLocalDateTime());
            }
            account.setFailedLoginAttempts(rs.getInt("failed_login_attempts"));
            Timestamp loginLock = rs.getTimestamp("login_locked_until");
            if (loginLock != null) {
                account.setLoginLockedUntil(loginLock.toLocalDateTime());
            }
        } catch (SQLException ignored) {
            // DB chưa có các cột bộ đếm/lock — giữ giá trị mặc định
        }

        return account;
    }
}
