package repository;

import config.AdminConfig;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Truy cập thông tin cụm DB (Citus coordinator + 2 worker + 2 standby) và các node ứng dụng.
 *
 * <ul>
 *     <li>{@link #getClusterForAccount(String)}: xác định cụm worker chứa tài khoản bằng metadata
 *         phân mảnh của Citus (query coordinator).</li>
 *     <li>{@link #getNodeStatuses()}: TCP probe 5 node DB + 2 bank server + load balancer.</li>
 *     <li>{@link #controlContainer(String, String)}: start/stop/restart container DB trong whitelist.</li>
 * </ul>
 */
public class AdminClusterRepository {

    private static final String CLUSTER_1 = "Worker1-Cluster";
    private static final String CLUSTER_2 = "Worker2-Cluster";

    /** 5 container DB duy nhất được phép điều khiển từ console admin. */
    private static final Set<String> ALLOWED_CONTAINERS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "citus_worker_1",
            "citus_worker_2",
            "citus_worker_1_standby",
            "citus_worker_2_standby",
            "citus_coordinator"
    )));

    private static final Set<String> ALLOWED_ACTIONS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "start", "stop", "restart"
    )));

    /** Timeout mặc định khi probe TCP một node (ms). */
    private static final int DEFAULT_PROBE_TIMEOUT_MS = 800;

    private final AdminConfig config = AdminConfig.getInstance();
    private final List<WorkerCluster> clusters;

    public AdminClusterRepository() {
        this.clusters = List.of(
                new WorkerCluster(CLUSTER_1,
                        config.getWorker1PrimaryUrl(), config.getWorker1StandbyUrl(),
                        config.getDbUser(), config.getDbPassword()),
                new WorkerCluster(CLUSTER_2,
                        config.getWorker2PrimaryUrl(), config.getWorker2StandbyUrl(),
                        config.getDbUser(), config.getDbPassword())
        );
    }

    /**
     * @return 2 cụm worker theo thứ tự Worker1, Worker2.
     */
    public List<WorkerCluster> getClusters() {
        return clusters;
    }

    /**
     * Xác định cụm worker chứa tài khoản.
     *
     * <p>Query coordinator: {@code SELECT nodename FROM pg_dist_shard_placement WHERE shardid =
     * get_shard_id_for_distribution_column('accounts', ?::text)}. Nếu không xác định được
     * (coordinator lỗi, tài khoản chưa có shard, nodename lạ) → fallback cụm Worker1.</p>
     */
    public WorkerCluster getClusterForAccount(String accountId) {
        String node = findShardNodeName(accountId);
        if (node != null) {
            if (node.contains("worker-2")) {
                return clusters.get(1);
            }
            if (node.contains("worker-1")) {
                return clusters.get(0);
            }
        }
        return clusters.get(0);
    }

    /**
     * Tra tên node (nodename) trong metadata phân mảnh Citus cho tài khoản.
     *
     * @return tên node (ví dụ {@code citus-worker-2}) hoặc {@code null} nếu không xác định.
     */
    public String findShardNodeName(String accountId) {
        if (accountId == null || accountId.trim().isEmpty()) {
            return null;
        }
        String sql = "SELECT nodename FROM pg_dist_shard_placement "
                + "WHERE shardid = get_shard_id_for_distribution_column('accounts', ?::text)";
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getString("nodename");
                }
            }
        } catch (SQLException e) {
            System.err.println("[AdminCluster] (Lỗi xác định shard cho tài khoản " + accountId + ": "
                    + e.getMessage() + ")");
        }
        return null;
    }

    public boolean isTcpPortOpen(String host, int port, int timeoutMs) {
        if (host == null || host.trim().isEmpty() || port <= 0) {
            return false;
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host.trim(), port), Math.max(timeoutMs, 1));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Trạng thái các node: 5 node DB (coordinator 5433, worker1 5441, worker1 standby 5442,
     * worker2 5451, worker2 standby 5452) + bank server 8080/8081 + load balancer 9000.
     *
     * <p>Mỗi row gồm: {@code node} (khóa node), {@code role}, {@code endpoint}, {@code status}
     * (ONLINE/OFFLINE), {@code container} (tên container DB nếu có, rỗng với node ứng dụng).</p>
     */
    public List<Map<String, String>> getNodeStatuses() {
        List<Map<String, String>> result = new ArrayList<>();
        String host = config.getDbHost();

        addNodeStatus(result, "COORDINATOR", "COORDINATOR",
                host, config.getDbPort(), "citus_coordinator");
        addNodeStatus(result, "WORKER_1_PRIMARY", "WORKER_PRIMARY",
                host, config.getWorker1PrimaryPort(), "citus_worker_1");
        addNodeStatus(result, "WORKER_1_STANDBY", "WORKER_STANDBY",
                host, config.getWorker1StandbyPort(), "citus_worker_1_standby");
        addNodeStatus(result, "WORKER_2_PRIMARY", "WORKER_PRIMARY",
                host, config.getWorker2PrimaryPort(), "citus_worker_2");
        addNodeStatus(result, "WORKER_2_STANDBY", "WORKER_STANDBY",
                host, config.getWorker2StandbyPort(), "citus_worker_2_standby");

        addNodeStatus(result, "BANK_SERVER_1", "BANK_SERVER",
                host, config.getBankServer1Port(), "");
        addNodeStatus(result, "BANK_SERVER_2", "BANK_SERVER",
                host, config.getBankServer2Port(), "");
        addNodeStatus(result, "LOAD_BALANCER", "LOAD_BALANCER",
                host, config.getLoadBalancerPort(), "");

        return result;
    }

    /**
     * start/stop/restart container DB. Chỉ chấp nhận 5 container trong whitelist.
     *
     * @return {@code "SUCCESS: ..."} / {@code "REJECTED: ..."} / {@code "ERROR ..."}.
     */
    public String controlContainer(String containerName, String action) {
        if (containerName == null || !ALLOWED_CONTAINERS.contains(containerName.trim())) {
            return "REJECTED: Container không nằm trong danh sách cho phép (" + containerName + ")";
        }
        if (action == null || !ALLOWED_ACTIONS.contains(action.trim().toLowerCase())) {
            return "REJECTED: Hành động không hợp lệ (chỉ chấp nhận start/stop/restart): " + action;
        }

        String container = containerName.trim();
        String act = action.trim().toLowerCase();

        try {
            ProcessBuilder pb = new ProcessBuilder("docker", act, container);
            pb.redirectErrorStream(true);
            Process process = pb.start();

            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }
            int exitCode = process.waitFor();
            if (exitCode == 0) {
                System.out.println("[AdminCluster] -> ĐÃ " + act.toUpperCase() + " CONTAINER [" + container + "] THÀNH CÔNG!");
                return "SUCCESS: " + act.toUpperCase() + " " + container;
            }
            System.err.println("[AdminCluster] (Lỗi " + act + " container " + container + ": " + output.toString().trim() + ")");
            return "ERROR (Code " + exitCode + "): " + output.toString().trim();
        } catch (Exception e) {
            System.err.println("[AdminCluster] (Lỗi gọi docker " + act + " " + container + ": " + e.getMessage() + ")");
            return "ERROR: " + e.getMessage();
        }
    }

    // ============================ helpers ============================

    private void addNodeStatus(List<Map<String, String>> result, String nodeKey, String role,
                               String host, int port, String container) {
        boolean online = isTcpPortOpen(host, port, DEFAULT_PROBE_TIMEOUT_MS);
        Map<String, String> row = new LinkedHashMap<>();
        row.put("node", nodeKey);
        row.put("role", role);
        row.put("endpoint", host + ":" + port);
        row.put("status", online ? "ONLINE" : "OFFLINE");
        row.put("container", container != null ? container : "");
        result.add(row);
    }
}
