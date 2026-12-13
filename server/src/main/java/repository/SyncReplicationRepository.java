package repository;

import model.Account;
import model.Transaction;

import java.io.InputStream;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Properties;

public class SyncReplicationRepository {

    private static final SyncReplicationRepository INSTANCE = new SyncReplicationRepository();

    private final WorkerNodeCluster worker1Cluster;
    private final WorkerNodeCluster worker2Cluster;
    private final boolean enabled;

    private SyncReplicationRepository() {
        Properties props = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("db.properties")) {
            if (in != null) {
                props.load(in);
            }
        } catch (Exception ignored) {}

        this.enabled = Boolean.parseBoolean(props.getProperty("db.replication.enabled", "true"));
        String host = props.getProperty("db.host", "127.0.0.1");
        String dbName = props.getProperty("db.name", "bankingDB");
        String user = props.getProperty("db.username", "postgres");
        String password = props.getProperty("db.password", "");

        int w1PrimaryPort = Integer.parseInt(props.getProperty("db.worker1.primary.port", "5441"));
        int w1StandbyPort = Integer.parseInt(props.getProperty("db.worker1.standby.port", "5442"));
        int w2PrimaryPort = Integer.parseInt(props.getProperty("db.worker2.primary.port", "5451"));
        int w2StandbyPort = Integer.parseInt(props.getProperty("db.worker2.standby.port", "5452"));

        String w1PrimaryUrl = String.format("jdbc:postgresql://%s:%d/%s", host, w1PrimaryPort, dbName);
        String w1StandbyUrl = String.format("jdbc:postgresql://%s:%d/%s", host, w1StandbyPort, dbName);
        String w2PrimaryUrl = String.format("jdbc:postgresql://%s:%d/%s", host, w2PrimaryPort, dbName);
        String w2StandbyUrl = String.format("jdbc:postgresql://%s:%d/%s", host, w2StandbyPort, dbName);

        this.worker1Cluster = new WorkerNodeCluster("Worker1-Cluster", w1PrimaryUrl, w1StandbyUrl, user, password);
        this.worker2Cluster = new WorkerNodeCluster("Worker2-Cluster", w2PrimaryUrl, w2StandbyUrl, user, password);
    }

    public static SyncReplicationRepository getInstance() {
        return INSTANCE;
    }

    /**
     * Xác định tài khoản thuộc phân mảnh Worker nào (Worker 1 hay Worker 2)
     */
    public WorkerNodeCluster getTargetClusterForAccount(String accountId) {
        if (accountId == null) return worker1Cluster;
        String sql = "SELECT nodename FROM pg_dist_shard_placement WHERE shardid = get_shard_id_for_distribution_column('accounts', ?::text)";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String node = rs.getString("nodename");
                    if (node != null && node.contains("worker-2")) {
                        return worker2Cluster;
                    }
                }
            }
        } catch (Exception ignored) {}
        return worker1Cluster;
    }

    /**
     * TÁC VỤ 1: ĐỒNG BỘ TẠO MỚI TÀI KHOẢN SANG STANDBY CỦA WORKER TƯƠNG ỨNG
     */
    public void replicateCreateAccount(Account account) {
        if (!enabled || account == null) return;
        WorkerNodeCluster targetCluster = getTargetClusterForAccount(account.getAccountId());
        if (FailoverManager.getInstance().isFailedOver(targetCluster.getClusterName())) {
            return; // đang failover: dữ liệu đã được ghi trực tiếp vào standby
        }

        try (Connection standbyConn = targetCluster.getStandbyConnection()) {
            standbyConn.setAutoCommit(false);
            String sql = "INSERT INTO accounts (account_id, full_name, cccd, phone, password, pin, balance, status, created_at) " +
                         "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                         "ON CONFLICT (account_id) DO UPDATE SET balance = EXCLUDED.balance, status = EXCLUDED.status";
            try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
                ps.setString(1, account.getAccountId());
                ps.setString(2, account.getFullName());
                ps.setString(3, account.getCccd());
                ps.setString(4, account.getPhone());
                ps.setString(5, account.getPassword());
                ps.setString(6, account.getPin());
                ps.setBigDecimal(7, account.getBalance() != null ? account.getBalance() : BigDecimal.ZERO);
                ps.setString(8, account.getStatus() != null ? account.getStatus() : "ACTIVE");
                ps.setTimestamp(9, Timestamp.valueOf(account.getCreatedAt()));
                ps.executeUpdate();
            }
            standbyConn.commit();
            System.out.println("[Replication] -> ĐÃ ĐỒNG BỘ TÀI KHOẢN MỚI [" + account.getAccountId() + 
                               "] SANG BẢN SAO [" + targetCluster.getClusterName() + " STANDBY] THÀNH CÔNG!");
        } catch (SQLException e) {
            System.err.println("[Replication] (Lỗi đồng bộ sang " + targetCluster.getClusterName() + " Standby: " + e.getMessage() + ")");
        }
    }

    /**
     * TÁC VỤ 2: ĐỒNG BỘ CẬP NHẬT SỐ DƯ (TRỪ TIỀN / CỘNG TIỀN) SANG STANDBY CỦA WORKER TƯƠNG ỨNG
     */
    public void replicateUpdateBalance(String accountId, BigDecimal amount, boolean isCredit) {
        if (!enabled || accountId == null || amount == null) return;
        WorkerNodeCluster targetCluster = getTargetClusterForAccount(accountId);
        if (FailoverManager.getInstance().isFailedOver(targetCluster.getClusterName())) {
            return; // đang failover: dữ liệu đã được ghi trực tiếp vào standby
        }

        try (Connection standbyConn = targetCluster.getStandbyConnection()) {
            standbyConn.setAutoCommit(false);
            String op = isCredit ? "+" : "-";
            String sql = "UPDATE accounts SET balance = balance " + op + " ? WHERE account_id = ?";
            try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
                ps.setBigDecimal(1, amount);
                ps.setString(2, accountId);
                int rows = ps.executeUpdate();
                if (rows > 0) {
                    standbyConn.commit();
                    System.out.println("[Replication] -> ĐÃ ĐỒNG BỘ " + (isCredit ? "CỘNG " : "TRỪ ") + amount + 
                                       " CHO TÀI KHOẢN [" + accountId + "] SANG BẢN SAO [" + targetCluster.getClusterName() + " STANDBY] THÀNH CÔNG!");
                } else {
                    standbyConn.rollback();
                }
            }
        } catch (SQLException e) {
            System.err.println("[Replication] (Lỗi cập nhật số dư sang " + targetCluster.getClusterName() + " Standby: " + e.getMessage() + ")");
        }
    }

    /**
     * TÁC VỤ 3: ĐỒNG BỘ LỊCH SỬ GIAO DỊCH SANG STANDBY CỦA WORKER TƯƠNG ỨNG
     */
    public void replicateTransaction(Transaction tx) {
        if (!enabled || tx == null) return;
        WorkerNodeCluster clusterFrom = getTargetClusterForAccount(tx.getFromAccount());
        saveTxToStandby(clusterFrom, tx);

        WorkerNodeCluster clusterTo = getTargetClusterForAccount(tx.getToAccount());
        if (clusterTo != clusterFrom && !FailoverManager.getInstance().isFailedOver(clusterTo.getClusterName())) {
            // Giao dịch liên worker (Cross-worker) -> Đồng bộ bản sao sang cả 2 worker standby
            saveTxToStandby(clusterTo, tx);
        }
    }

    private void saveTxToStandby(WorkerNodeCluster cluster, Transaction tx) {
        try (Connection standbyConn = cluster.getStandbyConnection()) {
            standbyConn.setAutoCommit(false);
            String sql = "INSERT INTO transactions (transaction_id, from_account, to_account, amount, transaction_type, status, description, created_at) " +
                         "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (transaction_id, from_account) DO NOTHING";
            try (PreparedStatement ps = standbyConn.prepareStatement(sql)) {
                ps.setString(1, tx.getTransactionId());
                ps.setString(2, tx.getFromAccount());
                ps.setString(3, tx.getToAccount());
                ps.setBigDecimal(4, tx.getAmount());
                ps.setString(5, tx.getTransactionType());
                ps.setString(6, tx.getStatus());
                ps.setString(7, tx.getDescription());
                ps.setTimestamp(8, Timestamp.valueOf(tx.getCreatedAt()));
                ps.executeUpdate();
            }
            standbyConn.commit();
            System.out.println("[Replication] -> ĐÃ ĐỒNG BỘ GIAO DỊCH [" + tx.getTransactionId() + 
                               "] SANG BẢN SAO [" + cluster.getClusterName() + " STANDBY] THÀNH CÔNG!");
        } catch (SQLException e) {
            System.err.println("[Replication] (Lỗi lưu giao dịch sang " + cluster.getClusterName() + " Standby: " + e.getMessage() + ")");
        }
    }

    public WorkerNodeCluster getWorker1Cluster() {
        return worker1Cluster;
    }

    public WorkerNodeCluster getWorker2Cluster() {
        return worker2Cluster;
    }
}
