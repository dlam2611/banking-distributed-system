package repository;

import model.Account;
import model.Transaction;

import java.math.BigDecimal;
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
 * Truy cập outbox đồng bộ ({@code admin_sync_outbox} trên coordinator) và áp thay đổi lên
 * node standby ({@code accounts}, {@code transactions}, {@code admin_sync_applied}).
 *
 * <p>Repository chỉ chứa SQL + map row. Tầng service tự mở transaction:
 * với coordinator là transaction của thao tác ghi; với standby là
 * {@code setAutoCommit(false) → claimSyncId → áp thay đổi → commit/rollback}.</p>
 */
public class AdminReplicationRepository {

    /** Số lần thử tối đa trước khi outbox chuyển hẳn sang FAILED. */
    private static final int MAX_ATTEMPTS = 10;

    private static final String OUTBOX_COLUMNS =
            "sync_id, operation, account_id, target_cluster, payload, status, attempts, last_error, created_at";

    private static final String STANDBY_ACCOUNT_COLUMNS =
            "account_id, full_name, cccd, phone, password, pin, balance, status, created_at";

    // ============================ outbox (coordinator) ============================

    /**
     * Ghi 1 bản ghi outbox PENDING trong transaction của service.
     */
    public boolean enqueue(Connection coordinatorConn, SyncOperation op) throws SQLException {
        if (coordinatorConn == null || op == null) {
            return false;
        }
        String syncId = (op.getSyncId() != null && !op.getSyncId().trim().isEmpty())
                ? op.getSyncId().trim()
                : UUID.randomUUID().toString();
        op.setSyncId(syncId);
        if (op.getStatus() == null || op.getStatus().trim().isEmpty()) {
            op.setStatus(SyncOperation.STATUS_PENDING);
        }
        if (op.getCreatedAt() == null) {
            op.setCreatedAt(LocalDateTime.now());
        }
        String targetCluster = (op.getTargetCluster() != null && !op.getTargetCluster().trim().isEmpty())
                ? op.getTargetCluster().trim()
                : "Worker1-Cluster";

        String sql = "INSERT INTO admin_sync_outbox (sync_id, operation, account_id, target_cluster, payload, "
                + "status, attempts, last_error, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = coordinatorConn.prepareStatement(sql)) {
            ps.setString(1, syncId);
            ps.setString(2, op.getOperation());
            ps.setString(3, op.getAccountId());
            ps.setString(4, targetCluster);
            ps.setString(5, op.getPayload());
            ps.setString(6, op.getStatus());
            ps.setInt(7, op.getAttempts());
            ps.setString(8, op.getLastError());
            Timestamp createdAt = Timestamp.valueOf(op.getCreatedAt());
            ps.setTimestamp(9, createdAt);
            ps.setTimestamp(10, createdAt);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Đọc các bản ghi outbox còn PENDING (cũ nhất trước) để replay.
     * Bảng thiếu/lỗi DB → danh sách rỗng.
     */
    public List<SyncOperation> findPending(int limit) {
        int safeLimit = limit <= 0 ? 100 : Math.min(limit, 1000);
        List<SyncOperation> operations = new ArrayList<>();

        String sql = "SELECT " + OUTBOX_COLUMNS + " FROM admin_sync_outbox "
                + "WHERE status = 'PENDING' ORDER BY created_at ASC LIMIT ?";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, safeLimit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    operations.add(mapOutboxRow(rs));
                }
            }
        } catch (SQLException e) {
            System.err.println("[AdminReplicationRepository] (Không đọc được outbox PENDING: " + e.getMessage() + ")");
        }
        return operations;
    }

    /** Đánh dấu đã đồng bộ thành công. Không ném exception. */
    public void markApplied(String syncId) {
        if (syncId == null || syncId.trim().isEmpty()) {
            return;
        }
        String sql = "UPDATE admin_sync_outbox SET status = 'APPLIED', updated_at = CURRENT_TIMESTAMP "
                + "WHERE sync_id = ?";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, syncId.trim());
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[AdminReplicationRepository] (Không cập nhật được outbox ["
                    + syncId + "] sang APPLIED: " + e.getMessage() + ")");
        }
    }

    /**
     * Ghi nhận 1 lần đồng bộ thất bại: tăng attempts, lưu lỗi; nếu attempts ≥ 10 → FAILED,
     * ngược lại quay về PENDING để daemon replay tiếp. Không ném exception.
     */
    public void markFailed(String syncId, String error) {
        if (syncId == null || syncId.trim().isEmpty()) {
            return;
        }
        String sql = "UPDATE admin_sync_outbox SET attempts = attempts + 1, last_error = ?, "
                + "status = CASE WHEN attempts + 1 >= ? THEN 'FAILED' ELSE 'PENDING' END, "
                + "updated_at = CURRENT_TIMESTAMP WHERE sync_id = ?";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, error);
            ps.setInt(2, MAX_ATTEMPTS);
            ps.setString(3, syncId.trim());
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[AdminReplicationRepository] (Không cập nhật được outbox ["
                    + syncId + "] khi lỗi: " + e.getMessage() + ")");
        }
    }

    /** Số bản ghi outbox còn PENDING; bảng thiếu/lỗi → 0. */
    public int countPending() {
        String sql = "SELECT COUNT(*) FROM admin_sync_outbox WHERE status = 'PENDING'";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            System.err.println("[AdminReplicationRepository] (Không đếm được outbox PENDING: " + e.getMessage() + ")");
        }
        return 0;
    }

    // ============================ thao tác trên standby ============================

    /**
     * Claim 1 syncId trên standby (idempotent marker).
     *
     * @return true nếu vừa claim được (lần đầu áp dụng), false nếu đã áp dụng trước đó.
     */
    public boolean claimSyncId(Connection standbyConn, String syncId) throws SQLException {
        String sql = "INSERT INTO admin_sync_applied (sync_id) VALUES (?) ON CONFLICT (sync_id) DO NOTHING";
        try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
            ps.setString(1, syncId);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Upsert toàn bộ hồ sơ tài khoản lên standby (dùng cho ACCOUNT_CREATE + reconcile).
     */
    public boolean upsertAccount(Connection standbyConn, Account account) throws SQLException {
        String sql = "INSERT INTO accounts (account_id, full_name, cccd, phone, password, pin, balance, status, "
                + "created_at, failed_pin_attempts, pin_locked_until, failed_login_attempts, login_locked_until) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (account_id) DO UPDATE SET "
                + "full_name = EXCLUDED.full_name, cccd = EXCLUDED.cccd, phone = EXCLUDED.phone, "
                + "password = EXCLUDED.password, pin = EXCLUDED.pin, balance = EXCLUDED.balance, "
                + "status = EXCLUDED.status, created_at = EXCLUDED.created_at, "
                + "failed_pin_attempts = EXCLUDED.failed_pin_attempts, "
                + "pin_locked_until = EXCLUDED.pin_locked_until, "
                + "failed_login_attempts = EXCLUDED.failed_login_attempts, "
                + "login_locked_until = EXCLUDED.login_locked_until";
        try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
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

    public boolean updateProfile(Connection standbyConn, String accountId, String fullName, String cccd, String phone)
            throws SQLException {
        String sql = "UPDATE accounts SET full_name = ?, cccd = ?, phone = ? WHERE account_id = ?";
        try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
            ps.setString(1, fullName);
            ps.setString(2, cccd);
            ps.setString(3, phone);
            ps.setString(4, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean updateStatus(Connection standbyConn, String accountId, String status) throws SQLException {
        String normalized = status != null ? status.trim().toUpperCase(java.util.Locale.ROOT) : "";
        String sql;
        if ("ACTIVE".equals(normalized)) {
            sql = "UPDATE accounts SET status = ?, failed_pin_attempts = 0, pin_locked_until = NULL, "
                    + "failed_login_attempts = 0, login_locked_until = NULL WHERE account_id = ?";
        } else {
            sql = "UPDATE accounts SET status = ? WHERE account_id = ?";
        }
        try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
            ps.setString(1, normalized);
            ps.setString(2, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean updatePin(Connection standbyConn, String accountId, String pinHash) throws SQLException {
        String sql = "UPDATE accounts SET pin = ?, failed_pin_attempts = 0, pin_locked_until = NULL "
                + "WHERE account_id = ?";
        try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
            ps.setString(1, pinHash);
            ps.setString(2, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean resetPinLock(Connection standbyConn, String accountId) throws SQLException {
        String sql = "UPDATE accounts SET failed_pin_attempts = 0, pin_locked_until = NULL WHERE account_id = ?";
        try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean resetLoginLock(Connection standbyConn, String accountId) throws SQLException {
        String sql = "UPDATE accounts SET failed_login_attempts = 0, login_locked_until = NULL WHERE account_id = ?";
        try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Cộng/trừ số dư trên standby. Không cho số dư âm.
     */
    public boolean balanceDelta(Connection standbyConn, String accountId, BigDecimal delta) throws SQLException {
        String sql = "UPDATE accounts SET balance = balance + ? WHERE account_id = ? AND balance + ? >= 0";
        try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
            BigDecimal amount = delta != null ? delta : BigDecimal.ZERO;
            ps.setBigDecimal(1, amount);
            ps.setString(2, accountId);
            ps.setBigDecimal(3, amount);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean insertTransaction(Connection standbyConn, Transaction tx) throws SQLException {
        String sql = "INSERT INTO transactions (transaction_id, from_account, to_account, amount, "
                + "transaction_type, status, description, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (transaction_id, from_account) DO NOTHING";
        try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
            ps.setString(1, tx.getTransactionId());
            ps.setString(2, tx.getFromAccount());
            ps.setString(3, tx.getToAccount());
            ps.setBigDecimal(4, tx.getAmount());
            ps.setString(5, tx.getTransactionType() != null ? tx.getTransactionType() : "TRANSFER");
            ps.setString(6, tx.getStatus() != null ? tx.getStatus() : "SUCCESS");
            ps.setString(7, tx.getDescription());
            ps.setTimestamp(8, Timestamp.valueOf(tx.getCreatedAt() != null
                    ? tx.getCreatedAt() : LocalDateTime.now()));
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Đọc toàn bộ tài khoản đang có trên node standby của 1 cụm (phục vụ reconcile).
     *
     * @throws SQLException khi không kết nối được standby hoặc không đọc được bảng accounts
     *                      (để tầng service báo node OFFLINE thay vì upsert toàn bộ danh sách).
     */
    public List<Account> loadStandbyAccounts(WorkerCluster cluster) throws SQLException {
        List<Account> accounts = new ArrayList<>();
        String sql = "SELECT " + STANDBY_ACCOUNT_COLUMNS + " FROM accounts";
        try (Connection conn = cluster.getStandbyConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                accounts.add(mapStandbyAccount(rs));
            }
        } catch (SQLException e) {
            System.err.println("[Replication] (Lỗi đọc tài khoản trên " + cluster.getStandbyNodeName()
                    + " - " + cluster.getStandbyUrl() + ": " + e.getMessage() + ")");
            throw e;
        }
        return accounts;
    }

    // ============================ helpers ============================

    private SyncOperation mapOutboxRow(ResultSet rs) throws SQLException {
        SyncOperation op = new SyncOperation();
        op.setSyncId(rs.getString("sync_id"));
        op.setOperation(rs.getString("operation"));
        op.setAccountId(rs.getString("account_id"));
        op.setTargetCluster(rs.getString("target_cluster"));
        op.setPayload(rs.getString("payload"));
        op.setStatus(rs.getString("status"));
        op.setAttempts(rs.getInt("attempts"));
        op.setLastError(rs.getString("last_error"));
        Timestamp createdAt = rs.getTimestamp("created_at");
        op.setCreatedAt(createdAt != null ? createdAt.toLocalDateTime() : LocalDateTime.now());
        return op;
    }

    /** Đọc toàn bộ giao dịch trên standby của một cụm (dùng cho đối soát). */
    public List<Transaction> loadStandbyTransactions(WorkerCluster cluster) throws SQLException {
        List<Transaction> list = new ArrayList<>();
        String sql = "SELECT transaction_id, from_account, to_account, amount, transaction_type, status, description, created_at FROM transactions";
        try (Connection conn = cluster.getStandbyConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Transaction tx = new Transaction();
                tx.setTransactionId(rs.getString("transaction_id"));
                tx.setFromAccount(rs.getString("from_account"));
                tx.setToAccount(rs.getString("to_account"));
                tx.setAmount(rs.getBigDecimal("amount"));
                tx.setTransactionType(rs.getString("transaction_type"));
                tx.setStatus(rs.getString("status"));
                tx.setDescription(rs.getString("description"));
                Timestamp ts = rs.getTimestamp("created_at");
                tx.setCreatedAt(ts != null ? ts.toLocalDateTime() : LocalDateTime.now());
                list.add(tx);
            }
        }
        return list;
    }

    /** Dọn tài khoản "mồ côi" trên standby (không thuộc phạm vi shard của cụm này). */
    /** Xoa cac giao dich tren standby khong thuoc pham vi cum (dam bao standby = ban sao primary). */
    public int deleteTransactionsNotIn(Connection standbyConn, java.util.Collection<String> keepFromAccounts) throws SQLException {
        if (keepFromAccounts == null || keepFromAccounts.isEmpty()) {
            return 0;
        }
        StringBuilder sb = new StringBuilder("DELETE FROM transactions WHERE from_account NOT IN (");
        for (int i = 0; i < keepFromAccounts.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('?');
        }
        sb.append(')');
        try (PreparedStatement ps = standbyConn.prepareStatement(sb.toString())) {
            int idx = 1;
            for (String id : keepFromAccounts) {
                ps.setString(idx++, id);
            }
            return ps.executeUpdate();
        }
    }
    public int deleteAccountsNotIn(Connection standbyConn, java.util.Collection<String> keepIds) throws SQLException {
        if (keepIds == null || keepIds.isEmpty()) {
            return 0;
        }
        StringBuilder sql = new StringBuilder("DELETE FROM accounts WHERE account_id NOT IN (");
        int index = 0;
        for (String ignored : keepIds) {
            if (index++ > 0) {
                sql.append(',');
            }
            sql.append('?');
        }
        sql.append(')');
        try (PreparedStatement ps = standbyConn.prepareStatement(sql.toString())) {
            int i = 1;
            for (String id : keepIds) {
                ps.setString(i++, id);
            }
            return ps.executeUpdate();
        }
    }

    private Account mapStandbyAccount(ResultSet rs) throws SQLException {
        Timestamp ts = rs.getTimestamp("created_at");
        return new Account(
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
    }
}
