package service;

import config.AdminConfig;
import model.Account;
import model.Transaction;
import repository.AdminAccountRepository;
import repository.AdminAuditRepository;
import repository.AdminClusterRepository;
import repository.AdminDB;
import repository.AdminReplicationRepository;
import repository.AdminTransactionRepository;
import repository.SyncOperation;
import repository.WorkerCluster;
import util.JsonUtil;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Điều phối đồng bộ dữ liệu admin → node standby.
 *
 * Luồng bắt buộc cho MỌI thao tác ghi (contract §7.1, §8):
 *   1. Service nghiệp vụ mở transaction coordinator: thay đổi dữ liệu + audit + enqueue(outbox PENDING) → commit.
 *   2. Service gọi dispatch(syncId) để áp NGAY lên standby, trả danh sách map (node/cluster/status/detail).
 *   3. Daemon {@link AdminSyncRecoveryDaemon} replay các outbox PENDING còn lại khi standby sập.
 *
 * Marker admin_sync_applied(sync_id) bảo đảm áp dụng lặp lại vẫn idempotent.
 */
public class AdminSyncService {

    // Operation của outbox (contract §7.1)
    public static final String OP_ACCOUNT_CREATE = "ACCOUNT_CREATE";
    public static final String OP_ACCOUNT_UPDATE = "ACCOUNT_UPDATE";
    public static final String OP_ACCOUNT_STATUS = "ACCOUNT_STATUS";
    public static final String OP_ACCOUNT_PIN = "ACCOUNT_PIN";
    public static final String OP_ACCOUNT_RESET_PIN_LOCK = "ACCOUNT_RESET_PIN_LOCK";
    public static final String OP_ACCOUNT_RESET_LOGIN = "ACCOUNT_RESET_LOGIN";
    public static final String OP_BALANCE_DELTA = "BALANCE_DELTA";
    public static final String OP_TRANSACTION_INSERT = "TRANSACTION_INSERT";

    /** Tên action ghi audit cho đối soát đồng bộ (contract §7.2). */
    public static final String ACTION_SYNC_RECONCILE = "SYNC_RECONCILE";

    private static final String SYNC_SUCCESS = "SUCCESS";
    private static final String SYNC_PENDING = "PENDING";
    private static final String SYNC_FAILED = "FAILED";
    private static final String SYNC_SKIPPED = "SKIPPED";

    /** Đã kiểm tra sự tồn tại của bảng outbox trên node hiện tại chưa (cache theo URL node). */
    private static volatile String outboxTableNodeKey = null;
    private static volatile boolean outboxTableAvailable = false;

    private static boolean outboxAvailable(java.sql.Connection conn) {
        String key;
        try {
            key = conn.getMetaData().getURL();
        } catch (java.sql.SQLException e) {
            key = "";
        }
        if (key != null && key.equals(outboxTableNodeKey)) {
            return outboxTableAvailable;
        }
        try (java.sql.PreparedStatement ps = conn.prepareStatement("SELECT to_regclass('public.admin_sync_outbox')");
             java.sql.ResultSet rs = ps.executeQuery()) {
            boolean exists = rs.next() && rs.getString(1) != null;
            outboxTableNodeKey = key;
            outboxTableAvailable = exists;
            return exists;
        } catch (java.sql.SQLException e) {
            return true;
        }
    }
    private static final int MAX_ATTEMPTS = 10;

    private final AdminClusterRepository clusterRepository;
    private final AdminReplicationRepository replicationRepository;
    private final AdminAccountRepository accountRepository;
    private final AdminAuditRepository auditRepository;
    private final AdminTransactionRepository transactionRepository = new AdminTransactionRepository();

    /**
     * Cache SyncOperation theo syncId để dispatch() ngay sau commit không phải đọc lại DB
     * (tránh race với outbox vừa ghi). Vẫn fallback sang findPending khi server vừa khởi động lại.
     */
    private final Map<String, SyncOperation> pendingCache = new ConcurrentHashMap<>();

    public AdminSyncService() {
        this(new AdminClusterRepository(), new AdminReplicationRepository(),
                new AdminAccountRepository(), new AdminAuditRepository());
    }

    public AdminSyncService(AdminClusterRepository clusterRepository,
                            AdminReplicationRepository replicationRepository,
                            AdminAccountRepository accountRepository) {
        this(clusterRepository, replicationRepository, accountRepository, new AdminAuditRepository());
    }

    public AdminSyncService(AdminClusterRepository clusterRepository,
                            AdminReplicationRepository replicationRepository,
                            AdminAccountRepository accountRepository,
                            AdminAuditRepository auditRepository) {
        this.clusterRepository = clusterRepository;
        this.replicationRepository = replicationRepository;
        this.accountRepository = accountRepository;
        this.auditRepository = auditRepository;
    }

    /**
     * Ghi 1 bản ghi outbox PENDING TRONG CÙNG transaction coordinator của thao tác ghi.
     *
     * @return syncId để service gọi dispatch() ngay sau commit.
     */
    public String enqueue(Connection coordinatorConn, String operation, String accountId, String payload) throws SQLException {
        if (coordinatorConn == null) {
            throw new SQLException("Không có connection coordinator để ghi outbox đồng bộ!");
        }
        // Trên standby (cụm đang failover) không có bảng outbox local -> bỏ qua, tránh abort transaction.
        if (!outboxAvailable(coordinatorConn)) {
            System.err.println("[admin-server] (Bỏ qua outbox: bảng admin_sync_outbox không có trên node đang dùng)");
            return null;
        }
        WorkerCluster cluster = resolveCluster(accountId);

        SyncOperation op = new SyncOperation();
        op.setSyncId(UUID.randomUUID().toString());
        op.setOperation(operation);
        op.setAccountId(accountId);
        op.setTargetCluster(cluster.getClusterName());
        op.setPayload(payload);
        op.setStatus(SYNC_PENDING);

        pendingCache.put(op.getSyncId(), op);

        boolean queued = replicationRepository.enqueue(coordinatorConn, op);
        if (!queued) {
            System.err.println("[Replication] (Không ghi được outbox cho thao tác " + operation
                    + " - tài khoản [" + accountId + "])");
        }
        return op.getSyncId();
    }

    /**
     * Áp ngay 1 bản ghi outbox lên standby tương ứng (transaction riêng, idempotent theo sync_id).
     *
     * @return danh sách map: node, cluster, status (SUCCESS/PENDING/FAILED/SKIPPED), detail
     */
    public List<Map<String, String>> dispatch(String syncId) {
        List<Map<String, String>> rows = new ArrayList<>();
        if (syncId == null || syncId.trim().isEmpty()) {
            return rows;
        }

        SyncOperation op = pendingCache.get(syncId.trim());
        if (op == null) {
            op = loadOperationFromPending(syncId.trim());
        }
        if (op == null) {
            System.err.println("[Replication] (Không tìm thấy bản ghi outbox [" + syncId + "] để đồng bộ!)");
            return rows;
        }

        WorkerCluster cluster = findCluster(op.getTargetCluster());
        String node = cluster != null ? cluster.getStandbyNodeName() : op.getTargetCluster();

        if (!isReplicationEnabled()) {
            rows.add(syncRow(node, op.getTargetCluster(), SYNC_SKIPPED,
                    "Đồng bộ đang tắt (db.replication.enabled=false) - chỉ ghi nhận outbox PENDING"));
            return rows;
        }
        if (cluster == null) {
            replicationRepository.markFailed(op.getSyncId(), "Không xác định được cụm standby: " + op.getTargetCluster());
            rows.add(syncRow(node, op.getTargetCluster(), SYNC_PENDING,
                    "Chưa xác định được cụm standby - sẽ được đồng bộ bù sau"));
            return rows;
        }

        try (Connection standbyConn = cluster.getStandbyConnection()) {
            standbyConn.setAutoCommit(false);
            try {
                boolean claimed = replicationRepository.claimSyncId(standbyConn, op.getSyncId());
                if (!claimed) {
                    standbyConn.rollback();
                    replicationRepository.markApplied(op.getSyncId());
                    rows.add(syncRow(node, cluster.getClusterName(), SYNC_SUCCESS,
                            "Bản ghi đã được áp dụng trước đó (idempotent)"));
                    return rows;
                }

                boolean applied = applyOperation(standbyConn, op);
                if (!applied) {
                    standbyConn.rollback();
                    replicationRepository.markFailed(op.getSyncId(), "Không áp dụng được thao tác " + op.getOperation());
                    rows.add(syncRow(node, cluster.getClusterName(), nextStatus(op),
                            "Đồng bộ thất bại - đã ghi nhận để replay sau"));
                    System.err.println("[Replication] (Lỗi đồng bộ " + op.getOperation()
                            + " cho tài khoản [" + op.getAccountId() + "] sang " + cluster.getClusterName() + " Standby)");
                    return rows;
                }

                standbyConn.commit();
            } catch (SQLException e) {
                safeRollback(standbyConn);
                replicationRepository.markFailed(op.getSyncId(), e.getMessage());
                rows.add(syncRow(node, cluster.getClusterName(), nextStatus(op),
                        "Đồng bộ thất bại: " + e.getMessage()));
                System.err.println("[Replication] (Lỗi đồng bộ " + op.getOperation()
                        + " sang " + cluster.getClusterName() + " Standby: " + e.getMessage() + ")");
                return rows;
            } finally {
                try {
                    standbyConn.setAutoCommit(true);
                } catch (SQLException ignored) {}
            }
        } catch (SQLException e) {
            replicationRepository.markFailed(op.getSyncId(), e.getMessage());
            rows.add(syncRow(node, cluster.getClusterName(), nextStatus(op),
                    "Không kết nối được standby: " + e.getMessage()));
            System.err.println("[Replication] (Không kết nối được " + cluster.getClusterName()
                    + " Standby: " + e.getMessage() + ")");
            return rows;
        }

        replicationRepository.markApplied(op.getSyncId());
        pendingCache.remove(op.getSyncId());
        rows.add(syncRow(node, cluster.getClusterName(), SYNC_SUCCESS, "Đã đồng bộ sang standby"));
        System.out.println("[Replication] -> ĐÃ ĐỒNG BỘ " + op.getOperation()
                + " (tài khoản [" + op.getAccountId() + "]) SANG BẢN SAO [" + node + "] THÀNH CÔNG!");
        return rows;
    }

    /** Daemon gọi định kỳ: replay toàn bộ outbox còn PENDING (standby sập → tự đồng bộ lại khi sống). */
    public void replayPending() {
        if (!isReplicationEnabled()) {
            return;
        }
        List<SyncOperation> pending;
        try {
            pending = replicationRepository.findPending(100);
        } catch (Exception e) {
            System.err.println("[Replication] (Lỗi đọc outbox PENDING: " + e.getMessage() + ")");
            return;
        }
        if (pending == null || pending.isEmpty()) {
            return;
        }

        System.out.println("[Replication] -> Bắt đầu replay " + pending.size() + " bản ghi outbox PENDING...");
        int success = 0;
        for (SyncOperation op : pending) {
            if (op == null || op.getSyncId() == null) {
                continue;
            }
            pendingCache.put(op.getSyncId(), op);
            List<Map<String, String>> rows = dispatch(op.getSyncId());
            if (!rows.isEmpty() && SYNC_SUCCESS.equalsIgnoreCase(rows.get(0).get("status"))) {
                success++;
            }
        }
        System.out.println("[Replication] -> Replay xong: " + success + "/" + pending.size() + " bản ghi đồng bộ thành công.");
    }

    /**
     * ADMIN_SYNC_RECONCILE: đối soát toàn bộ accounts (coordinator ↔ từng standby)
     * và sửa lệch ngay. Trả về mỗi cụm 1 dòng: node, cluster, checked, missing, updated, mismatched, status, detail.
     */
    public List<Map<String, String>> reconcile() {
        List<Map<String, String>> rows = new ArrayList<>();

        List<Account> coordinatorAccounts;
        try {
            coordinatorAccounts = accountRepository.findAll();
        } catch (SQLException e) {
            System.err.println("[Replication] (Lỗi đọc danh sách tài khoản coordinator: " + e.getMessage() + ")");
            coordinatorAccounts = new ArrayList<>();
        }

        Map<String, Account> coordinatorById = new HashMap<>();
        for (Account account : coordinatorAccounts) {
            if (account != null && account.getAccountId() != null) {
                coordinatorById.put(account.getAccountId(), account);
            }
        }

        List<WorkerCluster> clusters = new ArrayList<>();
        try {
            List<WorkerCluster> loaded = clusterRepository.getClusters();
            if (loaded != null) {
                clusters.addAll(loaded);
            }
        } catch (Exception e) {
            System.err.println("[Replication] (Lỗi đọc danh sách cụm: " + e.getMessage() + ")");
        }

        if (clusters.isEmpty()) {
            System.err.println("[Replication] (Không có cụm standby nào để đối soát!)");
            return rows;
        }

        // Xác định cụm sở hữu từng tài khoản (shard placement) để đối soát đúng phạm vi:
        // mỗi standby chỉ giữ bản sao các tài khoản thuộc worker tương ứng.
        Map<String, String> clusterOfAccount = new HashMap<>();
        for (String accountId : coordinatorById.keySet()) {
            try {
                WorkerCluster owner = clusterRepository.getClusterForAccount(accountId);
                clusterOfAccount.put(accountId, owner != null ? owner.getClusterName() : null);
            } catch (Exception e) {
                clusterOfAccount.put(accountId, null);
            }
        }

        for (WorkerCluster cluster : clusters) {
            Map<String, Account> expected = new HashMap<>();
            for (Map.Entry<String, Account> entry : coordinatorById.entrySet()) {
                if (cluster.getClusterName().equalsIgnoreCase(clusterOfAccount.get(entry.getKey()))) {
                    expected.put(entry.getKey(), entry.getValue());
                }
            }

            int checked = expected.size();
            int missing = 0;
            int updated = 0;
            int mismatched = 0;
            int txChecked = 0;
            int txMissing = 0;
            int txInserted = 0;
                int txPurged = 0;
            int purged = 0;
            String status;
            String detail;

            try {
                List<Account> standbyAccounts = replicationRepository.loadStandbyAccounts(cluster);
                Map<String, Account> standbyById = new HashMap<>();
                if (standbyAccounts != null) {
                    for (Account account : standbyAccounts) {
                        if (account != null && account.getAccountId() != null) {
                            standbyById.put(account.getAccountId(), account);
                        }
                    }
                }

                List<Account> needFix = new ArrayList<>();
                for (Account coordinatorAccount : expected.values()) {
                    Account standbyAccount = standbyById.get(coordinatorAccount.getAccountId());
                    if (standbyAccount == null) {
                        missing++;
                        needFix.add(coordinatorAccount);
                    } else if (isDifferent(coordinatorAccount, standbyAccount)) {
                        needFix.add(coordinatorAccount);
                    }
                }

                int requested = needFix.size();
                int repaired = 0;
                int failed = 0;

                if (requested > 0) {
                    try (Connection standbyConn = cluster.getStandbyConnection()) {
                        standbyConn.setAutoCommit(false);
                        try {
                            for (Account account : needFix) {
                                if (replicationRepository.upsertAccount(standbyConn, account)) {
                                    repaired++;
                                } else {
                                    failed++;
                                }
                            }
                            if (failed > 0) {
                                standbyConn.rollback();
                            } else {
                                standbyConn.commit();
                            }
                        } catch (SQLException e) {
                            safeRollback(standbyConn);
                            failed = requested;
                            repaired = 0;
                            System.err.println("[Replication] (Lỗi sửa lệch cho " + cluster.getClusterName()
                                    + " Standby: " + e.getMessage() + ")");
                        } finally {
                            try {
                                standbyConn.setAutoCommit(true);
                            } catch (SQLException ignored) {}
                        }
                    }
                }

                // ---- Đồng bộ TRANSACTIONS còn thiếu (sửa lệch khi standby chết lúc ghi) ----
                List<String> scopeIds = new ArrayList<>(expected.keySet());
                if (!scopeIds.isEmpty()) {
                    try {
                        List<Transaction> coordinatorTxs = transactionRepository.findByAccounts(scopeIds);
                        // Standby phải là bản sao đúng của primary cùng cụm: transactions phân mảnh theo
                        // from_account nên chỉ đồng bộ các giao dịch có from_account thuộc cụm này.
                        Set<String> scopeIdSet = new HashSet<>(scopeIds);
                        coordinatorTxs.removeIf(t -> t == null || !scopeIdSet.contains(t.getFromAccount()));
                        List<Transaction> standbyTxs = replicationRepository.loadStandbyTransactions(cluster);
                        Set<String> standbyKeys = new HashSet<>();
                        for (Transaction t : standbyTxs) {
                            if (t != null) {
                                standbyKeys.add(t.getTransactionId() + "|" + t.getFromAccount());
                            }
                        }
                        List<Transaction> txNeedFix = new ArrayList<>();
                        for (Transaction t : coordinatorTxs) {
                            txChecked++;
                            if (!standbyKeys.contains(t.getTransactionId() + "|" + t.getFromAccount())) {
                                txMissing++;
                                txNeedFix.add(t);
                            }
                        }
                        if (!txNeedFix.isEmpty()) {
                            try (Connection standbyConn = cluster.getStandbyConnection()) {
                                standbyConn.setAutoCommit(false);
                                try {
                                    for (Transaction t : txNeedFix) {
                                        if (replicationRepository.insertTransaction(standbyConn, t)) {
                                            txInserted++;
                                        }
                                    }
                                    standbyConn.commit();
                                } catch (SQLException e) {
                                    safeRollback(standbyConn);
                                    System.err.println("[Replication] (Lỗi bổ sung transactions cho "
                                            + cluster.getClusterName() + " Standby: " + e.getMessage() + ")");
                                } finally {
                                    try {
                                        standbyConn.setAutoCommit(true);
                                    } catch (SQLException ignored) {}
                                }
                            }
                        }
                    } catch (SQLException e) {
                        System.err.println("[Replication] (Lỗi đối soát transactions " + cluster.getClusterName()
                                + " Standby: " + e.getMessage() + ")");
                    }

                    // ---- Dọn giao dịch thừa trên standby (standby phải là bản sao đúng của primary) ----
                    try (Connection standbyConn = cluster.getStandbyConnection()) {
                        txPurged = replicationRepository.deleteTransactionsNotIn(standbyConn, scopeIds);
                    } catch (SQLException e) {
                        System.err.println("[Replication] (Lỗi dọn giao dịch thừa " + cluster.getClusterName()
                                + " Standby: " + e.getMessage() + ")");
                    }
                    // ---- Dọn tài khoản mồ côi (không thuộc shard của cụm này) ----
                    try (Connection standbyConn = cluster.getStandbyConnection()) {
                        purged = replicationRepository.deleteAccountsNotIn(standbyConn, scopeIds);
                    } catch (SQLException e) {
                        System.err.println("[Replication] (Lỗi dọn tài khoản mồ côi " + cluster.getClusterName()
                                + " Standby: " + e.getMessage() + ")");
                    }
                }

                updated = repaired;
                // mismatched = số bản ghi CÒN lệch sau khi sửa (kỳ vọng = 0)
                mismatched = requested - repaired;
                status = mismatched == 0 ? SYNC_SUCCESS : SYNC_FAILED;
                detail = "Đối soát " + checked + " tài khoản: thiếu " + missing
                        + ", đã sửa " + updated
                        + (failed > 0 ? ", lỗi " + failed : "")
                        + ", còn lệch " + mismatched
                        + "; giao dịch kiểm tra " + txChecked + ", thiếu " + txMissing
                        + ", đã bổ sung " + txInserted + ", dọn thừa " + txPurged
                        + "; dọn mồ côi " + purged;
                System.out.println("[Replication] -> ĐỐI SOÁT " + cluster.getClusterName()
                        + " STANDBY: " + detail + "!");
            } catch (SQLException e) {
                mismatched = checked;
                status = SYNC_FAILED;
                detail = "Không đối soát được: " + e.getMessage();
                System.err.println("[Replication] (Lỗi đối soát " + cluster.getClusterName()
                        + " Standby: " + e.getMessage() + ")");
            }

            Map<String, String> row = new LinkedHashMap<>();
            row.put("node", cluster.getStandbyNodeName());
            row.put("cluster", cluster.getClusterName());
            row.put("checked", String.valueOf(checked));
            row.put("missing", String.valueOf(missing));
            row.put("updated", String.valueOf(updated));
            row.put("mismatched", String.valueOf(mismatched));
            row.put("txChecked", String.valueOf(txChecked));
            row.put("txMissing", String.valueOf(txMissing));
            row.put("txInserted", String.valueOf(txInserted));
            row.put("purged", String.valueOf(purged));
            row.put("status", status);
            row.put("detail", detail);
            rows.add(row);
        }

        return rows;
    }

    /**
     * ADMIN_SYNC_RECONCILE: đối soát + tự sửa lệch + ghi audit log thao tác quản trị.
     * (Contract yêu cầu ghi audit SYNC_RECONCILE nhưng reconcile() không có session → overload này.)
     */
    public List<Map<String, String>> reconcile(AdminSession session, String clientIp) {
        List<Map<String, String>> rows = reconcile();
        StringBuilder detail = new StringBuilder("Đối soát đồng bộ coordinator ↔ standby:");
        boolean allSuccess = true;
        if (rows.isEmpty()) {
            detail.append(" không có cụm standby nào được kiểm tra");
            allSuccess = false;
        }
        for (Map<String, String> row : rows) {
            detail.append(" [").append(row.get("node")).append(": còn lệch ").append(row.get("mismatched"))
                    .append(", đã sửa ").append(row.get("updated")).append("]");
            if (!SYNC_SUCCESS.equalsIgnoreCase(row.get("status"))) {
                allSuccess = false;
            }
        }
        writeAudit(session, ACTION_SYNC_RECONCILE, "SYNC_RECONCILE", detail.toString(),
                allSuccess ? SYNC_SUCCESS : SYNC_FAILED, clientIp);
        return rows;
    }

    /** Ghi audit log với connection riêng (không làm hỏng luồng nghiệp vụ nếu audit lỗi). */
    private void writeAudit(AdminSession session, String action, String target, String detail,
                            String status, String clientIp) {
        try (Connection conn = AdminDB.getConnection()) {
            auditRepository.insert(conn,
                    session != null ? session.getAdminId() : null,
                    session != null ? session.getUsername() : null,
                    action, target, detail, status, clientIp);
        } catch (SQLException e) {
            System.err.println("[admin-server] Không ghi được audit log [" + action + "]: " + e.getMessage());
        }
    }

    /** Áp 1 operation lên standby (đã trong transaction + đã claim sync_id). */
    private boolean applyOperation(Connection standbyConn, SyncOperation op) throws SQLException {
        String operation = op.getOperation() == null ? "" : op.getOperation().trim().toUpperCase();
        Map<String, String> payload = JsonUtil.parseJsonToMap(op.getPayload());
        String accountId = firstNonBlank(payload.get("accountId"), op.getAccountId());

        switch (operation) {
            case OP_ACCOUNT_CREATE: {
                Account account = JsonUtil.fromJson(op.getPayload(), Account.class);
                if (account == null || account.getAccountId() == null) {
                    return false;
                }
                return replicationRepository.upsertAccount(standbyConn, account);
            }
            case OP_ACCOUNT_UPDATE: {
                if (accountId == null) {
                    return false;
                }
                return replicationRepository.updateProfile(standbyConn, accountId,
                        payload.get("fullName"), payload.get("cccd"), payload.get("phone"));
            }
            case OP_ACCOUNT_STATUS: {
                if (accountId == null || payload.get("status") == null) {
                    return false;
                }
                return replicationRepository.updateStatus(standbyConn, accountId, payload.get("status"));
            }
            case OP_ACCOUNT_PIN: {
                if (accountId == null || payload.get("pinHash") == null) {
                    return false;
                }
                return replicationRepository.updatePin(standbyConn, accountId, payload.get("pinHash"));
            }
            case OP_ACCOUNT_RESET_PIN_LOCK: {
                if (accountId == null) {
                    return false;
                }
                return replicationRepository.resetPinLock(standbyConn, accountId);
            }
            case OP_ACCOUNT_RESET_LOGIN: {
                if (accountId == null) {
                    return false;
                }
                return replicationRepository.resetLoginLock(standbyConn, accountId);
            }
            case OP_BALANCE_DELTA: {
                if (accountId == null || payload.get("delta") == null) {
                    return false;
                }
                BigDecimal delta;
                try {
                    delta = new BigDecimal(payload.get("delta").trim());
                } catch (Exception e) {
                    return false;
                }
                return replicationRepository.balanceDelta(standbyConn, accountId, delta);
            }
            case OP_TRANSACTION_INSERT: {
                Transaction tx = JsonUtil.fromJson(op.getPayload(), Transaction.class);
                if (tx == null || tx.getTransactionId() == null) {
                    return false;
                }
                return replicationRepository.insertTransaction(standbyConn, tx);
            }
            default:
                System.err.println("[Replication] (Operation không được hỗ trợ: " + operation + ")");
                return false;
        }
    }

    /** Xác định cụm worker chứa tài khoản (dựa vào shard placement của coordinator). */
    private WorkerCluster resolveCluster(String accountId) {
        List<WorkerCluster> clusters = safeClusters();
        WorkerCluster fallback = clusters.isEmpty() ? null : clusters.get(0);
        if (accountId == null || fallback == null) {
            if (fallback == null) {
                // Không có config cụm: vẫn cần 1 giá trị target_cluster NOT NULL
                WorkerCluster dummy = new WorkerCluster("Worker1-Cluster", "", "", "", "");
                return dummy;
            }
            return fallback;
        }
        try {
            WorkerCluster cluster = clusterRepository.getClusterForAccount(accountId);
            if (cluster != null) {
                return cluster;
            }
        } catch (Exception e) {
            System.err.println("[Replication] (Lỗi xác định cụm cho tài khoản [" + accountId + "]: " + e.getMessage() + ")");
        }
        return fallback;
    }

    private WorkerCluster findCluster(String clusterName) {
        if (clusterName == null) {
            return null;
        }
        for (WorkerCluster cluster : safeClusters()) {
            if (cluster == null) {
                continue;
            }
            if (clusterName.equalsIgnoreCase(cluster.getClusterName())
                    || clusterName.equalsIgnoreCase(cluster.getStandbyNodeName())) {
                return cluster;
            }
        }
        return null;
    }

    private List<WorkerCluster> safeClusters() {
        try {
            List<WorkerCluster> clusters = clusterRepository.getClusters();
            return clusters != null ? clusters : new ArrayList<>();
        } catch (Exception e) {
            System.err.println("[Replication] (Lỗi đọc cấu hình cụm: " + e.getMessage() + ")");
            return new ArrayList<>();
        }
    }

    private SyncOperation loadOperationFromPending(String syncId) {
        try {
            List<SyncOperation> pending = replicationRepository.findPending(500);
            if (pending != null) {
                for (SyncOperation candidate : pending) {
                    if (candidate != null && syncId.equals(candidate.getSyncId())) {
                        return candidate;
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[Replication] (Lỗi đọc outbox để tìm [" + syncId + "]: " + e.getMessage() + ")");
        }
        return null;
    }

    private boolean isDifferent(Account coordinatorAccount, Account standbyAccount) {
        if (coordinatorAccount.getBalance() == null && standbyAccount.getBalance() != null) {
            return true;
        }
        if (coordinatorAccount.getBalance() != null
                && (standbyAccount.getBalance() == null
                || coordinatorAccount.getBalance().compareTo(standbyAccount.getBalance()) != 0)) {
            return true;
        }
        return !equalsIgnoreNull(coordinatorAccount.getStatus(), standbyAccount.getStatus())
                || !equalsIgnoreNull(coordinatorAccount.getFullName(), standbyAccount.getFullName())
                || !equalsIgnoreNull(coordinatorAccount.getCccd(), standbyAccount.getCccd())
                || !equalsIgnoreNull(coordinatorAccount.getPhone(), standbyAccount.getPhone());
    }

    private static boolean equalsIgnoreNull(String a, String b) {
        if (a == null) {
            return b == null;
        }
        return a.equals(b);
    }

    private Map<String, String> syncRow(String node, String clusterName, String status, String detail) {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("node", node != null ? node : "");
        row.put("cluster", clusterName != null ? clusterName : "");
        row.put("status", status);
        row.put("detail", detail != null ? detail : "");
        return row;
    }

    private String nextStatus(SyncOperation op) {
        int attempts = op.getAttempts() + 1;
        return attempts < MAX_ATTEMPTS ? SYNC_PENDING : SYNC_FAILED;
    }

    private void safeRollback(Connection conn) {
        try {
            conn.rollback();
        } catch (SQLException ignored) {}
    }

    private boolean isReplicationEnabled() {
        try {
            return AdminConfig.getInstance().isReplicationEnabled();
        } catch (Exception e) {
            System.err.println("[Replication] (Lỗi đọc cấu hình đồng bộ: " + e.getMessage() + ")");
            return false;
        }
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.trim().isEmpty()) {
            return first.trim();
        }
        if (second != null && !second.trim().isEmpty()) {
            return second.trim();
        }
        return null;
    }
}
