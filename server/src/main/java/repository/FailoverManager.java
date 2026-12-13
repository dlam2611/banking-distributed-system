package repository;

import model.Account;
import model.Transaction;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Quản lý FAILOVER mức ứng dụng cho từng cụm worker (worker1 / worker2).
 *
 * <p>Kiến trúc: Citus coordinator định tuyến mỗi shard vào 1 worker primary; mỗi primary có 1 node
 * standby (PostgreSQL thường) được ứng dụng đồng bộ liên tục. Khi primary của một cụm chết:</p>
 * <ul>
 *   <li>Toàn bộ thao tác đọc/ghi của các tài khoản thuộc cụm đó được chuyển sang <b>standby</b>
 *       (dùng bảng {@code failover_idempotency_keys} riêng, vì bảng idempotency gốc nằm trên shard đang chết).</li>
 *   <li>Giao dịch liên cụm có một bên thuộc cụm đang lỗi sẽ bị từ chối với lỗi rõ ràng
 *       (không thể atomic giữa 2 database).</li>
 *   <li>Khi primary sống lại: tự động đồng bộ ngược standby → primary (accounts + transactions)
 *       rồi chuyển về chế độ bình thường.</li>
 * </ul>
 */
public final class FailoverManager {

    private static final FailoverManager INSTANCE = new FailoverManager();

    /** Chu kỳ dò primary (giây) và số lần lỗi liên tiếp trước khi failover. */
    private static final long PROBE_INTERVAL_SECONDS = 2;
    private static final int FAILURE_THRESHOLD = 2;
    private static final int PROBE_TIMEOUT_MS = 800;

    private static final String FAILOVER_IDEM_TABLE = "failover_idempotency_keys";
    private static final String CREATE_FAILOVER_IDEM_SQL =
            "CREATE TABLE IF NOT EXISTS " + FAILOVER_IDEM_TABLE + " (" +
            " request_id VARCHAR(64) NOT NULL," +
            " account_id VARCHAR(20) NOT NULL," +
            " command VARCHAR(32) NOT NULL," +
            " status VARCHAR(20) NOT NULL," +
            " response_payload TEXT," +
            " created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP," +
            " CONSTRAINT pk_failover_idem PRIMARY KEY (request_id, account_id))";

    private final Map<String, ClusterState> states = new ConcurrentHashMap<>();
    private final ScheduledExecutorService probeScheduler;
    private final ExecutorService recoveryExecutor;
    private final AtomicBoolean started = new AtomicBoolean(false);

    private FailoverManager() {
        this.probeScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Failover-Probe");
            t.setDaemon(true);
            return t;
        });
        this.recoveryExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Failover-Recovery");
            t.setDaemon(true);
            return t;
        });
    }

    public static FailoverManager getInstance() {
        return INSTANCE;
    }

    private static final class ClusterState {
        private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
        private volatile boolean failedOver = false;
        private volatile long failedSince = 0;
        private final AtomicBoolean recovering = new AtomicBoolean(false);
    }

    // ------------------------------------------------------------------ vòng đời
    public void start() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        ensureFailoverSchema();
        probeScheduler.scheduleWithFixedDelay(this::probeAll, PROBE_INTERVAL_SECONDS, PROBE_INTERVAL_SECONDS, TimeUnit.SECONDS);
        System.out.println("[Failover] Đã khởi động bộ dò primary (chu kỳ " + PROBE_INTERVAL_SECONDS + "s, ngưỡng "
                + FAILURE_THRESHOLD + " lần lỗi liên tiếp).");
    }

    public void stop() {
        probeScheduler.shutdownNow();
        recoveryExecutor.shutdownNow();
    }

    // ------------------------------------------------------------------ API cho tầng repository/service
    /** Cụm chứa tài khoản (dựa trên metadata shard của coordinator). */
    public WorkerNodeCluster clusterFor(String accountId) {
        try {
            return SyncReplicationRepository.getInstance().getTargetClusterForAccount(accountId);
        } catch (Exception e) {
            return null;
        }
    }

    public boolean isFailedOver(String clusterName) {
        if (clusterName == null) {
            return false;
        }
        ClusterState state = states.get(clusterName);
        return state != null && state.failedOver;
    }

    public boolean isFailedOverAccount(String accountId) {
        WorkerNodeCluster cluster = clusterFor(accountId);
        return cluster != null && isFailedOver(cluster.getClusterName());
    }

    /** Có cụm nào đang failover không (dùng cho fallback tìm theo CCCD). */
    public boolean hasAnyFailover() {
        for (ClusterState state : states.values()) {
            if (state.failedOver) {
                return true;
            }
        }
        return false;
    }

    /**
     * Connection đọc/ghi cho MỘT tài khoản: bình thường → coordinator (Citus);
     * cụm của tài khoản đang lỗi → standby của cụm đó.
     */
    public Connection getConnection(String accountId) throws SQLException {
        WorkerNodeCluster cluster = clusterFor(accountId);
        if (cluster != null && isFailedOver(cluster.getClusterName())) {
            return cluster.getStandbyConnection();
        }
        return DBConnection.getConnection();
    }

    /**
     * Connection cho giao dịch chuyển tiền giữa 2 tài khoản.
     *
     * @return connection dùng được, hoặc {@code null} nếu 2 tài khoản khác cụm và một cụm đang lỗi
     *         (không thể atomic giữa 2 database).
     */
    public Connection getConnectionForTransfer(String fromAccount, String toAccount) throws SQLException {
        WorkerNodeCluster fromCluster = clusterFor(fromAccount);
        WorkerNodeCluster toCluster = clusterFor(toAccount);
        boolean fromFailed = fromCluster != null && isFailedOver(fromCluster.getClusterName());
        boolean toFailed = toCluster != null && isFailedOver(toCluster.getClusterName());

        boolean sameCluster = fromCluster != null && toCluster != null
                && fromCluster.getClusterName().equals(toCluster.getClusterName());

        if (sameCluster) {
            return fromFailed ? fromCluster.getStandbyConnection() : DBConnection.getConnection();
        }
        if (fromFailed || toFailed) {
            return null;
        }
        return DBConnection.getConnection();
    }

    /** Tên bảng idempotency tương ứng với chế độ hiện tại của tài khoản. */
    public String idempotencyTable(String accountId) {
        return isFailedOverAccount(accountId) ? FAILOVER_IDEM_TABLE : "idempotency_keys";
    }

    /**
     * Giao dịch có cần cơ chế bù trừ không: hai tài khoản khác cụm VÀ một trong hai cụm đang failover.
     * Khi đó không thể dùng 1 transaction ACID giữa Citus và standby.
     */
    public boolean isCrossClusterWithFailover(String fromAccount, String toAccount) {
        WorkerNodeCluster fromCluster = clusterFor(fromAccount);
        WorkerNodeCluster toCluster = clusterFor(toAccount);
        if (fromCluster == null || toCluster == null) {
            return false;
        }
        if (fromCluster.getClusterName().equals(toCluster.getClusterName())) {
            return false;
        }
        return isFailedOver(fromCluster.getClusterName()) || isFailedOver(toCluster.getClusterName());
    }

    /** Tìm tài khoản theo CCCD trên các standby (dùng khi coordinator không quét được đa shard). */
    public Account findAccountByCccdOnStandbys(String cccd) {
        if (cccd == null || cccd.trim().isEmpty()) {
            return null;
        }
        String sql = "SELECT account_id, full_name, cccd, phone, password, pin, balance, status, created_at " +
                     "FROM accounts WHERE cccd = ? LIMIT 1";
        for (WorkerNodeCluster cluster : clusters()) {
            try (Connection conn = cluster.getStandbyConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, cccd.trim());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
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
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** Trạng thái dạng text để log/giám sát. */
    public String describeStatus() {
        StringBuilder sb = new StringBuilder();
        for (WorkerNodeCluster cluster : clusters()) {
            ClusterState state = states.get(cluster.getClusterName());
            sb.append(cluster.getClusterName()).append('=')
              .append(state != null && state.failedOver ? "FAILOVER" : "NORMAL").append(' ');
        }
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ dò & failover
    private List<WorkerNodeCluster> clusters() {
        List<WorkerNodeCluster> list = new ArrayList<>();
        try {
            SyncReplicationRepository repo = SyncReplicationRepository.getInstance();
            if (repo.getWorker1Cluster() != null) list.add(repo.getWorker1Cluster());
            if (repo.getWorker2Cluster() != null) list.add(repo.getWorker2Cluster());
        } catch (Exception ignored) {
        }
        return list;
    }

    private ClusterState stateOf(WorkerNodeCluster cluster) {
        return states.computeIfAbsent(cluster.getClusterName(), k -> new ClusterState());
    }

    private void probeAll() {
        for (WorkerNodeCluster cluster : clusters()) {
            try {
                ClusterState state = stateOf(cluster);
                boolean reachable = isReachable(cluster.getPrimaryUrl(), PROBE_TIMEOUT_MS);

                if (!reachable) {
                    int failures = state.consecutiveFailures.incrementAndGet();
                    if (!state.failedOver && failures >= FAILURE_THRESHOLD) {
                        state.failedOver = true;
                        state.failedSince = System.currentTimeMillis();
                        System.err.println("[Failover] !!! PRIMARY của " + cluster.getClusterName()
                                + " KHÔNG PHẢN HỒI (" + failures + " lần) -> CHUYỂN SANG STANDBY.");
                    }
                } else {
                    state.consecutiveFailures.set(0);
                    if (state.failedOver && !state.recovering.get()) {
                        state.recovering.set(true);
                        recoveryExecutor.submit(() -> recoverCluster(cluster, state));
                    }
                }
            } catch (Throwable t) {
                System.err.println("[Failover] Lỗi dò cụm " + cluster.getClusterName() + ": " + t.getMessage());
            }
        }
    }

    private boolean isReachable(String jdbcUrl, int timeoutMs) {
        if (jdbcUrl == null) {
            return false;
        }
        try {
            String clean = jdbcUrl;
            int idx = clean.indexOf("//");
            if (idx >= 0) {
                clean = clean.substring(idx + 2);
            }
            int slash = clean.indexOf('/');
            if (slash >= 0) {
                clean = clean.substring(0, slash);
            }
            String host;
            int port = 5432;
            int colon = clean.lastIndexOf(':');
            if (colon > 0) {
                host = clean.substring(0, colon);
                port = Integer.parseInt(clean.substring(colon + 1));
            } else {
                host = clean;
            }
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), timeoutMs);
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ phục hồi
    private void recoverCluster(WorkerNodeCluster cluster, ClusterState state) {
        String name = cluster.getClusterName();
        try {
            // Chỉ phục hồi khi TẤT CẢ worker primary đã sẵn sàng: ghi vào Citus có thể cần nhiều node
            // (giao dịch liên cụm), nếu một node còn đang khởi động thì batch sẽ fail.
            if (!allPrimariesReachable()) {
                System.out.println("[Failover] " + name + ": primary đã sống lại nhưng các worker khác chưa sẵn sàng, "
                        + "giữ chế độ failover và thử lại sau.");
                return;
            }

            System.out.println("[Failover] -> Primary của " + name + " đã sống lại. Bắt đầu đồng bộ ngược standby -> primary...");
            List<Account> accounts = readStandbyAccounts(cluster);
            List<Transaction> transactions = readStandbyTransactions(cluster);
            int updatedAccounts = restoreAccountsToPrimary(accounts);
            int insertedTransactions = restoreTransactionsToPrimary(transactions);

            // CHỈ chuyển về bình thường khi đồng bộ thành công
            state.failedOver = false;
            state.consecutiveFailures.set(0);
            System.out.println("[Failover] -> ĐÃ PHỤC HỒI " + name + ": đồng bộ " + updatedAccounts
                    + " tài khoản, " + insertedTransactions + " giao dịch từ standby về primary. Chuyển về chế độ bình thường.");
        } catch (Throwable t) {
            System.err.println("[Failover] (Chưa phục hồi được " + name + ": " + t.getMessage()
                    + " - GIỮ chế độ failover và sẽ thử lại)");
        } finally {
            state.recovering.set(false);
        }
    }

    /** Tất cả worker primary đều kết nối được (dùng trước khi đồng bộ ngược vào Citus). */
    private boolean allPrimariesReachable() {
        List<WorkerNodeCluster> all = clusters();
        if (all.isEmpty()) {
            return false;
        }
        for (WorkerNodeCluster cluster : all) {
            if (!isReachable(cluster.getPrimaryUrl(), PROBE_TIMEOUT_MS)) {
                return false;
            }
        }
        return true;
    }

    private List<Account> readStandbyAccounts(WorkerNodeCluster cluster) throws SQLException {
        List<Account> list = new ArrayList<>();
        String sql = "SELECT account_id, full_name, cccd, phone, password, pin, balance, status, created_at, " +
                     "failed_pin_attempts, pin_locked_until, failed_login_attempts, login_locked_until FROM accounts";
        try (Connection conn = cluster.getStandbyConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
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
                try {
                    account.setFailedPinAttempts(rs.getInt("failed_pin_attempts"));
                    Timestamp lockPinTs = rs.getTimestamp("pin_locked_until");
                    if (lockPinTs != null) {
                        account.setPinLockedUntil(lockPinTs.toLocalDateTime());
                    }
                    account.setFailedLoginAttempts(rs.getInt("failed_login_attempts"));
                    Timestamp lockLoginTs = rs.getTimestamp("login_locked_until");
                    if (lockLoginTs != null) {
                        account.setLoginLockedUntil(lockLoginTs.toLocalDateTime());
                    }
                } catch (SQLException ignored) {
                }
                list.add(account);
            }
        }
        return list;
    }

    private List<Transaction> readStandbyTransactions(WorkerNodeCluster cluster) throws SQLException {
        List<Transaction> list = new ArrayList<>();
        String sql = "SELECT transaction_id, from_account, to_account, amount, transaction_type, status, description, created_at FROM transactions";
        try (Connection conn = cluster.getStandbyConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Timestamp ts = rs.getTimestamp("created_at");
                list.add(new Transaction(
                        rs.getString("transaction_id"),
                        rs.getString("from_account"),
                        rs.getString("to_account"),
                        rs.getBigDecimal("amount"),
                        rs.getString("transaction_type"),
                        rs.getString("status"),
                        rs.getString("description"),
                        ts != null ? ts.toLocalDateTime() : LocalDateTime.now()
                ));
            }
        }
        return list;
    }

    private int restoreAccountsToPrimary(List<Account> accounts) throws SQLException {
        if (accounts.isEmpty()) {
            return 0;
        }
        String sql = "INSERT INTO accounts (account_id, full_name, cccd, phone, password, pin, balance, status, created_at, " +
                     "failed_pin_attempts, pin_locked_until, failed_login_attempts, login_locked_until) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                     "ON CONFLICT (account_id) DO UPDATE SET balance = EXCLUDED.balance, status = EXCLUDED.status, " +
                     "full_name = EXCLUDED.full_name, cccd = EXCLUDED.cccd, phone = EXCLUDED.phone, " +
                     "password = EXCLUDED.password, pin = EXCLUDED.pin, " +
                     "failed_pin_attempts = EXCLUDED.failed_pin_attempts, pin_locked_until = EXCLUDED.pin_locked_until, " +
                     "failed_login_attempts = EXCLUDED.failed_login_attempts, login_locked_until = EXCLUDED.login_locked_until";
        int count = 0;
        try (Connection conn = DBConnection.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (Account account : accounts) {
                    ps.setString(1, account.getAccountId());
                    ps.setString(2, account.getFullName());
                    ps.setString(3, account.getCccd());
                    ps.setString(4, account.getPhone());
                    ps.setString(5, account.getPassword());
                    ps.setString(6, account.getPin());
                    ps.setBigDecimal(7, account.getBalance() != null ? account.getBalance() : BigDecimal.ZERO);
                    ps.setString(8, account.getStatus());
                    ps.setTimestamp(9, Timestamp.valueOf(account.getCreatedAt() != null ? account.getCreatedAt() : LocalDateTime.now()));
                    ps.setInt(10, account.getFailedPinAttempts());
                    ps.setTimestamp(11, account.getPinLockedUntil() != null ? Timestamp.valueOf(account.getPinLockedUntil()) : null);
                    ps.setInt(12, account.getFailedLoginAttempts());
                    ps.setTimestamp(13, account.getLoginLockedUntil() != null ? Timestamp.valueOf(account.getLoginLockedUntil()) : null);
                    ps.addBatch();
                }
                ps.executeBatch();
                count = accounts.size();
                conn.commit();
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            }
        }
        return count;
    }

    private int restoreTransactionsToPrimary(List<Transaction> transactions) throws SQLException {
        if (transactions.isEmpty()) {
            return 0;
        }
        String sql = "INSERT INTO transactions (transaction_id, from_account, to_account, amount, transaction_type, status, description, created_at) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (transaction_id, from_account) DO NOTHING";
        int count = 0;
        try (Connection conn = DBConnection.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (Transaction tx : transactions) {
                    ps.setString(1, tx.getTransactionId());
                    ps.setString(2, tx.getFromAccount());
                    ps.setString(3, tx.getToAccount());
                    ps.setBigDecimal(4, tx.getAmount());
                    ps.setString(5, tx.getTransactionType());
                    ps.setString(6, tx.getStatus());
                    ps.setString(7, tx.getDescription());
                    ps.setTimestamp(8, Timestamp.valueOf(tx.getCreatedAt() != null ? tx.getCreatedAt() : LocalDateTime.now()));
                    ps.addBatch();
                }
                ps.executeBatch();
                count = transactions.size();
                conn.commit();
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            }
        }
        return count;
    }

    // ------------------------------------------------------------------ schema
    private void ensureFailoverSchema() {
        // Coordinator (bảng local, không phân mảnh)
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(CREATE_FAILOVER_IDEM_SQL)) {
            ps.execute();
        } catch (Exception e) {
            if (!isAlreadyExistsError(e)) {
                System.err.println("[Failover] Không tạo được bảng " + FAILOVER_IDEM_TABLE + " trên coordinator: " + e.getMessage());
            }
        }
        // Bảng giao dịch liên cụm đang xử lý (coordinator local) + bảng đánh dấu bước (mỗi side)
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps1 = conn.prepareStatement(PendingTransferRepository.CREATE_PENDING_SQL);
             PreparedStatement ps2 = conn.prepareStatement(PendingTransferRepository.CREATE_INDEX_SQL);
             PreparedStatement ps3 = conn.prepareStatement(PendingTransferRepository.CREATE_APPLIED_SQL)) {
            ps1.execute();
            ps2.execute();
            ps3.execute();
        } catch (Exception e) {
            if (!isAlreadyExistsError(e)) {
                System.err.println("[Failover] Không tạo được bảng pending_transfer/xfer_applied trên coordinator: " + e.getMessage());
            }
        }
        // Standby (dùng khi đã failover)
        for (WorkerNodeCluster cluster : clusters()) {
            try (Connection conn = cluster.getStandbyConnection();
                 PreparedStatement ps = conn.prepareStatement(CREATE_FAILOVER_IDEM_SQL)) {
                ps.execute();
            } catch (Exception e) {
                // Nhiều Bank Server khởi động đồng thời có thể đua tạo bảng -> bỏ qua lỗi "đã tồn tại"
                if (!isAlreadyExistsError(e)) {
                    System.err.println("[Failover] Không tạo được bảng " + FAILOVER_IDEM_TABLE + " trên standby "
                            + cluster.getClusterName() + ": " + e.getMessage());
                }
            }
            try (Connection conn = cluster.getStandbyConnection();
                 PreparedStatement ps = conn.prepareStatement(PendingTransferRepository.CREATE_APPLIED_SQL)) {
                ps.execute();
            } catch (Exception e) {
                if (!isAlreadyExistsError(e)) {
                    System.err.println("[Failover] Không tạo được bảng xfer_applied trên standby "
                            + cluster.getClusterName() + ": " + e.getMessage());
                }
            }
        }
    }

    private boolean isAlreadyExistsError(Throwable error) {
        Throwable current = error;
        while (current != null) {
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase();
                if (lower.contains("already exists") || lower.contains("duplicate key value")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }
}
