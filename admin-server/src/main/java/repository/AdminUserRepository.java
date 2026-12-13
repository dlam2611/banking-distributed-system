package repository;

import model.AdminUser;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Truy cập bảng {@code admin_users} trên coordinator (không phân mảnh).
 *
 * <p>Chỉ chứa SQL + map row; transaction do tầng service quản lý (các method nhận
 * {@link Connection} nếu cần chạy trong transaction chung).</p>
 */
public class AdminUserRepository {

    private static final String SELECT_COLUMNS =
            "admin_id, username, password, full_name, role, status, created_at, last_login_at";

    public AdminUser findByUsername(String username) throws SQLException {
        String sql = "SELECT " + SELECT_COLUMNS + " FROM admin_users WHERE username = ?";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapRow(rs);
                }
            }
        }
        return null;
    }

    public AdminUser findById(String adminId) throws SQLException {
        String sql = "SELECT " + SELECT_COLUMNS + " FROM admin_users WHERE admin_id = ?";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, adminId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapRow(rs);
                }
            }
        }
        return null;
    }

    public boolean existsByUsername(String username) throws SQLException {
        String sql = "SELECT 1 FROM admin_users WHERE username = ? LIMIT 1";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public boolean insert(AdminUser user) throws SQLException {
        String sql = "INSERT INTO admin_users (admin_id, username, password, full_name, role, status, created_at, last_login_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            String adminId = (user.getAdminId() != null && !user.getAdminId().trim().isEmpty())
                    ? user.getAdminId()
                    : UUID.randomUUID().toString();
            user.setAdminId(adminId);

            ps.setString(1, adminId);
            ps.setString(2, user.getUsername());
            ps.setString(3, user.getPassword());
            ps.setString(4, user.getFullName());
            ps.setString(5, user.getRole() != null ? user.getRole() : AdminUser.ROLE_ADMIN);
            ps.setString(6, user.getStatus() != null ? user.getStatus() : AdminUser.STATUS_ACTIVE);
            ps.setTimestamp(7, Timestamp.valueOf(user.getCreatedAt() != null ? user.getCreatedAt() : LocalDateTime.now()));
            if (user.getLastLoginAt() != null) {
                ps.setTimestamp(8, Timestamp.valueOf(user.getLastLoginAt()));
            } else {
                ps.setNull(8, java.sql.Types.TIMESTAMP);
            }
            return ps.executeUpdate() > 0;
        }
    }

    public List<AdminUser> findAll() throws SQLException {
        List<AdminUser> users = new ArrayList<>();
        String sql = "SELECT " + SELECT_COLUMNS + " FROM admin_users ORDER BY created_at DESC";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                users.add(mapRow(rs));
            }
        }
        return users;
    }

    public boolean updateLastLogin(String adminId, LocalDateTime at) throws SQLException {
        String sql = "UPDATE admin_users SET last_login_at = ? WHERE admin_id = ?";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.valueOf(at != null ? at : LocalDateTime.now()));
            ps.setString(2, adminId);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean updatePassword(String adminId, String hashedPassword) throws SQLException {
        String sql = "UPDATE admin_users SET password = ? WHERE admin_id = ?";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, hashedPassword);
            ps.setString(2, adminId);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean updateStatus(String adminId, String status) throws SQLException {
        String sql = "UPDATE admin_users SET status = ? WHERE admin_id = ?";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status);
            ps.setString(2, adminId);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Đếm số tài khoản admin. Bảng thiếu/lỗi DB → trả 0 (không ném exception).
     */
    public int countAll() {
        String sql = "SELECT COUNT(*) FROM admin_users";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            System.err.println("[AdminUserRepository] (Lỗi đếm số tài khoản admin: " + e.getMessage() + ")");
        }
        return 0;
    }

    private AdminUser mapRow(ResultSet rs) throws SQLException {
        AdminUser user = new AdminUser();
        user.setAdminId(rs.getString("admin_id"));
        user.setUsername(rs.getString("username"));
        user.setPassword(rs.getString("password"));
        user.setFullName(rs.getString("full_name"));
        user.setRole(rs.getString("role"));
        user.setStatus(rs.getString("status"));

        Timestamp created = rs.getTimestamp("created_at");
        user.setCreatedAt(created != null ? created.toLocalDateTime() : LocalDateTime.now());

        Timestamp lastLogin = rs.getTimestamp("last_login_at");
        user.setLastLoginAt(lastLogin != null ? lastLogin.toLocalDateTime() : null);
        return user;
    }
}
