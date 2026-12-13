package repository;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Định tuyến kết nối của admin-server theo tình trạng cụm chứa tài khoản.
 *
 * Bình thường: đi qua coordinator (Citus). Khi primary của cụm chứa tài khoản không phản hồi
 * (cụm đang failover): dùng standby của cụm đó, để admin vẫn có thể xử lý tài khoản
 * (mở khóa PIN, đặt lại PIN, khóa/mở tài khoản, điều chỉnh số dư...).
 */
public final class AdminConnectionRouter {

    private static final long CACHE_MILLIS = 2000;
    private static final int PROBE_TIMEOUT_MS = 600;

    private final AdminClusterRepository clusterRepository = new AdminClusterRepository();
    private final Map<String, Boolean> primaryAlive = new ConcurrentHashMap<>();
    private volatile long lastProbeAt = 0;

    /** Connection phù hợp để đọc/ghi một tài khoản cụ thể. */
    public Connection forAccount(String accountId) throws SQLException {
        WorkerCluster cluster = clusterRepository.getClusterForAccount(accountId);
        if (cluster != null && !isPrimaryAlive(cluster)) {
            return cluster.getStandbyConnection();
        }
        return AdminDB.getConnection();
    }

    /**
     * Kết nối đang dùng standby? (khi đó các bảng local của coordinator như admin_audit_logs,
     * admin_sync_outbox không tồn tại -> phần ghi audit/outbox phải bỏ qua).
     */
    public boolean isUsingStandby(String accountId) {
        WorkerCluster cluster = clusterRepository.getClusterForAccount(accountId);
        return cluster != null && !isPrimaryAlive(cluster);
    }

    private boolean isPrimaryAlive(WorkerCluster cluster) {
        long now = System.currentTimeMillis();
        if (now - lastProbeAt > CACHE_MILLIS) {
            lastProbeAt = now;
            primaryAlive.clear();
            for (WorkerCluster each : clusterRepository.getClusters()) {
                primaryAlive.put(each.getClusterName(), isReachable(each.getPrimaryUrl()));
            }
        }
        Boolean alive = primaryAlive.get(cluster.getClusterName());
        return alive == null || alive;
    }

    private boolean isReachable(String jdbcUrl) {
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
                socket.connect(new InetSocketAddress(host, port), PROBE_TIMEOUT_MS);
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }
}
