package repository;

import model.Account;

import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDateTime;

public class AccountRepository {

    public boolean create(Account account) throws SQLException {
        String sql = "INSERT INTO accounts (account_id, full_name, cccd, phone, password, pin, balance, status, created_at) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, account.getAccountId());
            ps.setString(2, account.getFullName());
            ps.setString(3, account.getCccd());
            ps.setString(4, account.getPhone());
            ps.setString(5, account.getPassword());
            ps.setString(6, account.getPin());
            ps.setBigDecimal(7, account.getBalance() != null ? account.getBalance() : BigDecimal.ZERO);
            ps.setString(8, account.getStatus() != null ? account.getStatus() : "ACTIVE");
            ps.setTimestamp(9, Timestamp.valueOf(account.getCreatedAt() != null ? account.getCreatedAt() : LocalDateTime.now()));

            return ps.executeUpdate() > 0;
        }
    }

    public Account findById(String accountId) throws SQLException {
        String sql = "SELECT account_id, full_name, cccd, phone, password, pin, balance, status, created_at, " +
                     "failed_pin_attempts, pin_locked_until, failed_login_attempts, login_locked_until " +
                     "FROM accounts WHERE account_id = ?";
        // Failover: nếu cụm chứa tài khoản đang lỗi primary -> đọc từ standby
        try (Connection conn = FailoverManager.getInstance().getConnection(accountId);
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

    public Account findByCccd(String cccd) throws SQLException {
        String sql = "SELECT account_id, full_name, cccd, phone, password, pin, balance, status, created_at, " +
                     "failed_pin_attempts, pin_locked_until, failed_login_attempts, login_locked_until " +
                     "FROM accounts WHERE cccd = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, cccd);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapRow(rs);
                }
            }
        }
        return null;
    }

    public boolean existsById(String accountId) throws SQLException {
        String sql = "SELECT 1 FROM accounts WHERE account_id = ? LIMIT 1";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public boolean existsByCccd(String cccd) throws SQLException {
        String sql = "SELECT 1 FROM accounts WHERE cccd = ? LIMIT 1";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, cccd);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public boolean existsByPhone(String phone) throws SQLException {
        String sql = "SELECT 1 FROM accounts WHERE phone = ? LIMIT 1";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, phone);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }



    public int debit(Connection conn, String accountId, BigDecimal amount) throws SQLException {
        String sql = "UPDATE accounts SET balance = balance - ? WHERE account_id = ? AND balance >= ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBigDecimal(1, amount);
            ps.setString(2, accountId);
            ps.setBigDecimal(3, amount);
            return ps.executeUpdate();
        }
    }



    public int credit(Connection conn, String accountId, BigDecimal amount) throws SQLException {
        String sql = "UPDATE accounts SET balance = balance + ? WHERE account_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBigDecimal(1, amount);
            ps.setString(2, accountId);
            return ps.executeUpdate();
        }
    }



    public void lockAccountForUpdate(Connection conn, String accountId) throws SQLException {
        String sql = "SELECT account_id, balance FROM accounts WHERE account_id = ? FOR UPDATE";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("Tài khoản không tồn tại để khóa: " + accountId);
                }
            }
        }
    }

    public boolean updatePassword(String accountId, String hashedPassword) throws SQLException {
        String sql = "UPDATE accounts SET password = ? WHERE account_id = ?";
        try (Connection conn = FailoverManager.getInstance().getConnection(accountId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, hashedPassword);
            ps.setString(2, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    public void incrementFailedPin(String accountId) {
        String sql = "UPDATE accounts SET failed_pin_attempts = COALESCE(failed_pin_attempts, 0) + 1 WHERE account_id = ?";
        try (Connection conn = FailoverManager.getInstance().getConnection(accountId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public void resetFailedPin(String accountId) {
        String sql = "UPDATE accounts SET failed_pin_attempts = 0, pin_locked_until = NULL WHERE account_id = ?";
        try (Connection conn = FailoverManager.getInstance().getConnection(accountId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public void lockPin(String accountId, LocalDateTime until) {
        String sql = "UPDATE accounts SET pin_locked_until = ? WHERE account_id = ?";
        try (Connection conn = FailoverManager.getInstance().getConnection(accountId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.valueOf(until));
            ps.setString(2, accountId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public void incrementFailedLogin(String accountId) {
        String sql = "UPDATE accounts SET failed_login_attempts = COALESCE(failed_login_attempts, 0) + 1 WHERE account_id = ? OR cccd = ?";
        try (Connection conn = FailoverManager.getInstance().getConnection(accountId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            ps.setString(2, accountId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public void resetFailedLogin(String accountId) {
        String sql = "UPDATE accounts SET failed_login_attempts = 0, login_locked_until = NULL WHERE account_id = ? OR cccd = ?";
        try (Connection conn = FailoverManager.getInstance().getConnection(accountId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            ps.setString(2, accountId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public void lockLogin(String accountId, LocalDateTime until) {
        String sql = "UPDATE accounts SET login_locked_until = ? WHERE account_id = ? OR cccd = ?";
        try (Connection conn = FailoverManager.getInstance().getConnection(accountId);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.valueOf(until));
            ps.setString(2, accountId);
            ps.setString(3, accountId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    private Account mapRow(ResultSet rs) throws SQLException {
        Timestamp ts = rs.getTimestamp("created_at");
        LocalDateTime createdAt = ts != null ? ts.toLocalDateTime() : LocalDateTime.now();

        Account acc = new Account(
                rs.getString("account_id"),
                rs.getString("full_name"),
                rs.getString("cccd"),
                rs.getString("phone"),
                rs.getString("password"),
                rs.getString("pin"),
                rs.getBigDecimal("balance"),
                rs.getString("status"),
                createdAt
        );

        try {
            acc.setFailedPinAttempts(rs.getInt("failed_pin_attempts"));
            Timestamp lockPinTs = rs.getTimestamp("pin_locked_until");
            if (lockPinTs != null) acc.setPinLockedUntil(lockPinTs.toLocalDateTime());
            acc.setFailedLoginAttempts(rs.getInt("failed_login_attempts"));
            Timestamp lockLoginTs = rs.getTimestamp("login_locked_until");
            if (lockLoginTs != null) acc.setLoginLockedUntil(lockLoginTs.toLocalDateTime());
        } catch (SQLException ignored) {
            // Trường hợp DB chưa cập nhật các cột mới
        }

        return acc;
    }
}
