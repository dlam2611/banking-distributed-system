package repository;

import model.Transaction;

import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class TransactionRepository {

    public boolean save(Connection conn, Transaction tx) throws SQLException {
        String sql = "INSERT INTO transactions (transaction_id, from_account, to_account, amount, transaction_type, status, description, created_at) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            String txId = tx.getTransactionId() != null ? tx.getTransactionId() : UUID.randomUUID().toString();
            tx.setTransactionId(txId);

            ps.setString(1, txId);
            ps.setString(2, tx.getFromAccount());
            ps.setString(3, tx.getToAccount());
            ps.setBigDecimal(4, tx.getAmount());
            ps.setString(5, tx.getTransactionType() != null ? tx.getTransactionType() : "TRANSFER");
            ps.setString(6, tx.getStatus() != null ? tx.getStatus() : "SUCCESS");
            ps.setString(7, tx.getDescription());
            ps.setTimestamp(8, Timestamp.valueOf(tx.getCreatedAt() != null ? tx.getCreatedAt() : LocalDateTime.now()));

            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Lấy giao dịch gần đây của một tài khoản.
     * Chỉ dùng 2 truy vấn (giao dịch + tên đối tác) thay vì N+1 như trước.
     */
    public List<Transaction> findRecentByAccount(String accountId, int limit) {
        if (accountId == null || accountId.trim().isEmpty()) {
            return new ArrayList<>();
        }
        String cleanAccount = accountId.trim();

        List<String> counterpartyIds = new ArrayList<>();
        List<Transaction> list;
        try (Connection conn = FailoverManager.getInstance().getConnection(cleanAccount)) {
            list = queryRecent(conn, cleanAccount, limit, counterpartyIds);
        } catch (SQLException e) {
            // Một worker primary khác đang chết -> câu quét đa shard thất bại.
            // Fallback: đọc từ standby của cụm chứa tài khoản.
            list = queryRecentFromStandby(cleanAccount, limit, counterpartyIds);
            if (list.isEmpty()) {
                System.err.println("Lỗi truy vấn lịch sử giao dịch: " + e.getMessage());
                return list;
            }
        }

        // 1 truy vấn lấy tên tất cả đối tác
        Map<String, String> names = findAccountNames(counterpartyIds);
        for (Transaction tx : list) {
            String name = names.get(tx.getCounterpartyName());
            if (name != null && !name.trim().isEmpty()) {
                tx.setCounterpartyName(name);
            }
        }
        return list;
    }

    /** Đọc giao dịch gần đây của tài khoản trên một connection cho trước. */
    private List<Transaction> queryRecent(Connection conn, String cleanAccount, int limit,
                                         List<String> counterpartyIds) throws SQLException {
        List<Transaction> list = new ArrayList<>();
        String sql = "SELECT * FROM transactions WHERE from_account = ? OR to_account = ? ORDER BY created_at DESC LIMIT ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, cleanAccount);
            ps.setString(2, cleanAccount);
            ps.setInt(3, limit > 0 ? limit : 10);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Transaction tx = new Transaction();
                    tx.setTransactionId(rs.getString("transaction_id"));
                    tx.setFromAccount(rs.getString("from_account"));
                    tx.setToAccount(rs.getString("to_account"));
                    tx.setAmount(rs.getBigDecimal("amount"));
                    tx.setTransactionType(rs.getString("transaction_type"));
                    tx.setStatus(rs.getString("status"));
                    tx.setDescription(rs.getString("description"));

                    String counterpartyId = cleanAccount.equals(tx.getFromAccount())
                            ? tx.getToAccount() : tx.getFromAccount();
                    tx.setCounterpartyName(counterpartyId);
                    if (counterpartyId != null && !counterpartyId.trim().isEmpty()) {
                        counterpartyIds.add(counterpartyId);
                    }

                    Timestamp ts = rs.getTimestamp("created_at");
                    if (ts != null) {
                        tx.setCreatedAt(ts.toLocalDateTime());
                    }
                    list.add(tx);
                }
            }
        }
        return list;
    }

    /** Fallback: đọc từ standby của cụm chứa tài khoản khi coordinator không quét được đa shard. */
    private List<Transaction> queryRecentFromStandby(String cleanAccount, int limit, List<String> counterpartyIds) {
        WorkerNodeCluster cluster = FailoverManager.getInstance().clusterFor(cleanAccount);
        if (cluster == null) {
            return new ArrayList<>();
        }
        try (Connection standby = cluster.getStandbyConnection()) {
            return queryRecent(standby, cleanAccount, limit, counterpartyIds);
        } catch (SQLException e) {
            System.err.println("Lỗi đọc lịch sử từ standby: " + e.getMessage());
            return new ArrayList<>();
        }
    }

    private Map<String, String> findAccountNames(List<String> accountIds) {        Map<String, String> names = new HashMap<>();
        if (accountIds == null || accountIds.isEmpty()) {
            return names;
        }
        List<String> unique = new ArrayList<>();
        for (String id : accountIds) {
            if (id != null && !id.trim().isEmpty() && !unique.contains(id)) {
                unique.add(id);
            }
        }
        if (unique.isEmpty()) {
            return names;
        }

        StringBuilder sql = new StringBuilder("SELECT account_id, full_name FROM accounts WHERE account_id IN (");
        for (int i = 0; i < unique.size(); i++) {
            if (i > 0) sql.append(',');
            sql.append('?');
        }
        sql.append(')');

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < unique.size(); i++) {
                ps.setString(i + 1, unique.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.put(rs.getString("account_id"), rs.getString("full_name"));
                }
            }
        } catch (SQLException e) {
            // Failover: coordinator khong truy van duoc (worker primary chet) -> doc ten tu cac standby
            for (WorkerNodeCluster cluster : standbyClusters()) {
                try (Connection conn = cluster.getStandbyConnection();
                     PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                    for (int i = 0; i < unique.size(); i++) {
                        ps.setString(i + 1, unique.get(i));
                    }
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            names.put(rs.getString("account_id"), rs.getString("full_name"));
                        }
                    }
                } catch (SQLException ignored) {
                }
            }
            if (names.isEmpty()) {
                System.err.println("Lỗi lấy tên đối tác giao dịch: " + e.getMessage());
            }
        }
        return names;
    }

    private List<WorkerNodeCluster> standbyClusters() {
        List<WorkerNodeCluster> clusters = new ArrayList<>();
        try {
            SyncReplicationRepository repo = SyncReplicationRepository.getInstance();
            if (repo.getWorker1Cluster() != null) clusters.add(repo.getWorker1Cluster());
            if (repo.getWorker2Cluster() != null) clusters.add(repo.getWorker2Cluster());
        } catch (Exception ignored) {
        }
        return clusters;
    }

    /**
     * Tổng số tiền đã chuyển/rút trong NGÀY của tài khoản (dùng để áp hạn mức ngày).
     * Trả 0 nếu có lỗi DB để không chặn nhầm giao dịch.
     */
    public BigDecimal sumTodayOutgoing(String accountId) {
        if (accountId == null || accountId.trim().isEmpty()) {
            return BigDecimal.ZERO;
        }
        String sql = "SELECT COALESCE(SUM(amount), 0) AS total FROM transactions " +
                     "WHERE from_account = ? AND status = 'SUCCESS' " +
                     "AND transaction_type IN ('TRANSFER', 'WITHDRAW') " +
                     "AND created_at >= CURRENT_DATE";
        try (Connection conn = FailoverManager.getInstance().getConnection(accountId.trim());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    BigDecimal total = rs.getBigDecimal("total");
                    return total != null ? total : BigDecimal.ZERO;
                }
            }
        } catch (SQLException e) {
            System.err.println("Lỗi tính hạn mức ngày: " + e.getMessage());
        }
        return BigDecimal.ZERO;
    }

    /** Dọn idempotency_keys cũ (mặc định 7 ngày) để bảng không phình vô hạn. */
    public int deleteOldIdempotencyKeys(int days) {
        if (days <= 0) {
            return 0;
        }
        // Không dùng NOW() trong câu lệnh vì Citus không cho STABLE function với tham chiếu cột
        // trên bảng phân mảnh; truyền mốc thời gian như một tham số.
        String sql = "DELETE FROM idempotency_keys WHERE created_at < ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.valueOf(LocalDateTime.now().minusDays(days)));
            return ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("Lỗi dọn idempotency_keys cũ: " + e.getMessage());
            return 0;
        }
    }
}
