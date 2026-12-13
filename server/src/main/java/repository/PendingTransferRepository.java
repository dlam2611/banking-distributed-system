package repository;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Truy cập bảng {@code pending_transfer} (coordinator, KHÔNG phân mảnh) và bảng đánh dấu
 * {@code xfer_applied} (có trên coordinator và từng standby) phục vụ chuyển tiền liên cụm
 * theo cơ chế bù trừ khi có cụm đang failover.
 */
public class PendingTransferRepository {

    public static final String CREATE_PENDING_SQL =
            "CREATE TABLE IF NOT EXISTS pending_transfer (" +
            " transfer_id VARCHAR(64) PRIMARY KEY," +
            " request_id VARCHAR(64)," +
            " from_account VARCHAR(20) NOT NULL," +
            " to_account VARCHAR(20) NOT NULL," +
            " amount NUMERIC(15,2) NOT NULL," +
            " description TEXT," +
            " status VARCHAR(20) NOT NULL," +
            " attempts INT NOT NULL DEFAULT 0," +
            " last_error TEXT," +
            " created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP," +
            " updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)";

    public static final String CREATE_INDEX_SQL =
            "CREATE INDEX IF NOT EXISTS idx_pending_transfer_status ON pending_transfer (status, updated_at)";

    public static final String CREATE_APPLIED_SQL =
            "CREATE TABLE IF NOT EXISTS xfer_applied (" +
            " transfer_id VARCHAR(64) NOT NULL," +
            " step VARCHAR(16) NOT NULL," +
            " applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP," +
            " CONSTRAINT pk_xfer_applied PRIMARY KEY (transfer_id, step))";

    // ------------------------------------------------------------------ pending_transfer (coordinator)
    public boolean create(PendingTransfer transfer) throws SQLException {
        String sql = "INSERT INTO pending_transfer (transfer_id, request_id, from_account, to_account, amount, description, status) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, transfer.getTransferId());
            ps.setString(2, transfer.getRequestId());
            ps.setString(3, transfer.getFromAccount());
            ps.setString(4, transfer.getToAccount());
            ps.setBigDecimal(5, transfer.getAmount());
            ps.setString(6, transfer.getDescription());
            ps.setString(7, transfer.getStatus());
            return ps.executeUpdate() > 0;
        }
    }

    public PendingTransfer find(String transferId) throws SQLException {
        String sql = "SELECT * FROM pending_transfer WHERE transfer_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, transferId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapRow(rs);
                }
            }
        }
        return null;
    }

    public void updateStatus(String transferId, String status, String lastError) {
        String sql = "UPDATE pending_transfer SET status = ?, last_error = ?, updated_at = NOW() WHERE transfer_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status);
            ps.setString(2, lastError);
            ps.setString(3, transferId);
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[CrossTransfer] (Lỗi cập nhật pending_transfer " + transferId + ": " + e.getMessage() + ")");
        }
    }

    public void increaseAttempts(String transferId, String lastError) {
        String sql = "UPDATE pending_transfer SET attempts = attempts + 1, last_error = ?, updated_at = NOW() WHERE transfer_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, lastError);
            ps.setString(2, transferId);
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[CrossTransfer] (Lỗi tăng attempts " + transferId + ": " + e.getMessage() + ")");
        }
    }

    /**
     * Các giao dịch cần daemon xử lý tiếp: còn INIT/DEBITED/REFUNDING và đã quá 10 giây
     * (tránh giành xử lý với request đang chạy).
     */
    public List<PendingTransfer> findRecoverable(int limit) {
        List<PendingTransfer> list = new ArrayList<>();
        String sql = "SELECT * FROM pending_transfer WHERE status IN ('INIT','DEBITED','REFUNDING') " +
                     "AND updated_at < NOW() - INTERVAL '10 seconds' ORDER BY created_at ASC LIMIT ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapRow(rs));
                }
            }
        } catch (SQLException e) {
            System.err.println("[CrossTransfer] (Lỗi đọc pending_transfer: " + e.getMessage() + ")");
        }
        return list;
    }

    public int countPending() {
        String sql = "SELECT count(*) FROM pending_transfer WHERE status IN ('INIT','DEBITED','REFUNDING')";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return rs.getInt(1);
            }
        } catch (SQLException ignored) {
        }
        return 0;
    }

    // ------------------------------------------------------------------ xfer_applied (mỗi side)
    /** Đánh dấu bước đã áp dụng; trả true nếu đây là lần đầu (cần thực hiện), false nếu đã làm rồi. */
    public boolean claimStep(Connection conn, String transferId, String step) throws SQLException {
        String sql = "INSERT INTO xfer_applied (transfer_id, step) VALUES (?, ?) ON CONFLICT (transfer_id, step) DO NOTHING";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, transferId);
            ps.setString(2, step);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean isStepApplied(Connection conn, String transferId, String step) throws SQLException {
        String sql = "SELECT 1 FROM xfer_applied WHERE transfer_id = ? AND step = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, transferId);
            ps.setString(2, step);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private PendingTransfer mapRow(ResultSet rs) throws SQLException {
        PendingTransfer transfer = new PendingTransfer();
        transfer.setTransferId(rs.getString("transfer_id"));
        transfer.setRequestId(rs.getString("request_id"));
        transfer.setFromAccount(rs.getString("from_account"));
        transfer.setToAccount(rs.getString("to_account"));
        BigDecimal amount = rs.getBigDecimal("amount");
        transfer.setAmount(amount);
        transfer.setDescription(rs.getString("description"));
        transfer.setStatus(rs.getString("status"));
        transfer.setAttempts(rs.getInt("attempts"));
        transfer.setLastError(rs.getString("last_error"));
        return transfer;
    }

    private Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now());
    }
}
