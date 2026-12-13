package service;

import config.AdminConfig;
import dto.admin.AdminContainerActionDTO;
import dto.admin.AdminTableQueryDTO;
import protocol.Status;
import repository.AdminAuditRepository;
import repository.AdminClusterRepository;
import repository.AdminDB;
import util.AdminDataJson;
import util.JsonUtil;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Vector;

/**
 * Nghiệp vụ hạ tầng: trạng thái node, điều khiển container DB, đọc bảng (data inspector).
 */
public class AdminClusterService {

    /** Tên action ghi audit (contract §7.2). */
    public static final String ACTION_CONTAINER = "CONTAINER_ACTION";

    private static final Set<String> ALLOWED_NODES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "COORDINATOR",
            "WORKER_1_PRIMARY",
            "WORKER_1_STANDBY",
            "WORKER_2_PRIMARY",
            "WORKER_2_STANDBY"
    )));

    /** Bảng được phép đọc qua inspector (chặn SQL injection bằng whitelist + regex). */
    private static final Set<String> ALLOWED_TABLES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "accounts",
            "transactions",
            "idempotency_keys",
            "system_access_logs",
            "admin_users",
            "admin_audit_logs",
            "admin_sync_outbox",
            "admin_sync_applied"
    )));

    private static final int MAX_ROWS = 200;
    private static final int TCP_TIMEOUT_MS = 1500;

    private final AdminClusterRepository clusterRepository;
    private final AdminAuditRepository auditRepository;

    public AdminClusterService() {
        this(new AdminClusterRepository(), new AdminAuditRepository());
    }

    public AdminClusterService(AdminClusterRepository clusterRepository, AdminAuditRepository auditRepository) {
        this.clusterRepository = clusterRepository;
        this.auditRepository = auditRepository;
    }

    /** ADMIN_CLUSTER_STATUS: trạng thái 5 node DB + 2 bank server + load balancer. */
    public ServiceResult status() {
        try {
            List<Map<String, String>> nodes = clusterRepository.getNodeStatuses();
            if (nodes == null) {
                nodes = new ArrayList<>();
            }
            return ServiceResult.success("Lấy trạng thái cụm thành công!", JsonUtil.toMapListJson(nodes));
        } catch (Exception e) {
            System.err.println("[admin-server] Lỗi khi lấy trạng thái cụm: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi khi lấy trạng thái cụm: " + e.getMessage());
        }
    }

    /** ADMIN_CONTAINER_ACTION: start/stop/restart 1 container DB (whitelist ở repository). */
    public ServiceResult containerAction(AdminContainerActionDTO dto, AdminSession session, String clientIp) {
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu điều khiển container không được để trống!");
        }
        String containerName = dto.getContainerName() != null ? dto.getContainerName().trim() : "";
        if (containerName.isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Tên container không được để trống!");
        }
        String action = dto.getAction() != null ? dto.getAction().trim().toLowerCase() : "";
        if (!"start".equals(action) && !"stop".equals(action) && !"restart".equals(action)) {
            return ServiceResult.error(Status.INVALID_INPUT,
                    "Hành động không hợp lệ (chỉ hỗ trợ start/stop/restart)!");
        }

        String result;
        try {
            result = clusterRepository.controlContainer(containerName, action);
        } catch (Exception e) {
            System.err.println("[admin-server] Lỗi điều khiển container [" + containerName + "]: " + e.getMessage());
            result = "ERROR: " + e.getMessage();
        }
        if (result == null || result.trim().isEmpty()) {
            result = "ERROR: Không nhận được phản hồi từ docker";
        }

        String upper = result.trim().toUpperCase();
        String auditStatus;
        ServiceResult serviceResult;
        if (upper.startsWith("SUCCESS")) {
            auditStatus = "SUCCESS";
            serviceResult = ServiceResult.success(result, null);
        } else if (upper.startsWith("REJECTED")) {
            auditStatus = "REJECTED";
            serviceResult = ServiceResult.error(Status.FORBIDDEN, result);
        } else {
            auditStatus = "ERROR";
            serviceResult = ServiceResult.error(Status.INTERNAL_ERROR, result);
        }

        writeAudit(session, ACTION_CONTAINER, containerName,
                "Điều khiển container: " + action + " " + containerName + " -> " + result,
                auditStatus, clientIp);
        return serviceResult;
    }

    /** ADMIN_TABLE_RECORDS: đọc tối đa 200 dòng của 1 bảng trên 1 node (data inspector). */
    public ServiceResult tableRecords(AdminTableQueryDTO dto) {
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu truy vấn bảng không được để trống!");
        }
        String nodeKey = dto.getNodeKey() != null ? dto.getNodeKey().trim().toUpperCase() : "";
        if (!ALLOWED_NODES.contains(nodeKey)) {
            return ServiceResult.error(Status.INVALID_INPUT,
                    "Node không hợp lệ (chỉ hỗ trợ COORDINATOR, WORKER_1_PRIMARY, WORKER_1_STANDBY, "
                            + "WORKER_2_PRIMARY, WORKER_2_STANDBY)!");
        }
        String tableName = dto.getTableName() != null ? dto.getTableName().trim().toLowerCase() : "";
        if (!tableName.matches("^[a-zA-Z0-9_]{1,64}$") || !ALLOWED_TABLES.contains(tableName)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Bảng không được phép truy vấn: "
                    + (tableName.isEmpty() ? "(trống)" : dto.getTableName()));
        }

        String sql = buildSelectSql(nodeKey, tableName);
        String jdbcUrl = resolveNodeUrl(nodeKey);
        // Worker primary cũng chạy Citus: nếu chạy câu SQL có hàm phân mảnh thì worker lại tự sinh
        // distributed query -> cố nối tới node khác bằng hostname (fe_sendauth / không phân giải được
        // tên khi node khác đang tắt). Vì vậy đọc TRỰC TIẾP các bảng shard trên worker.
        boolean workerPrimary = "WORKER_1_PRIMARY".equals(nodeKey) || "WORKER_2_PRIMARY".equals(nodeKey);

        try (Connection conn = AdminDB.connect(jdbcUrl)) {
            if (workerPrimary) {
                String unionSql = buildShardUnionSql(conn, tableName);
                if (unionSql == null) {
                    return ServiceResult.success("Đọc bảng [" + tableName + "] trên node [" + nodeKey
                            + "] thành công (0 dòng)!", AdminDataJson.toTableJson(new Vector<>(), new Vector<>()));
                }
                sql = unionSql;
            }
            try (PreparedStatement ps = conn.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {

            ResultSetMetaData meta = rs.getMetaData();
            int columnCount = meta.getColumnCount();

            Vector<String> columns = new Vector<>();
            for (int i = 1; i <= columnCount; i++) {
                columns.add(meta.getColumnName(i));
            }

            Vector<Vector<Object>> rows = new Vector<>();
            while (rs.next()) {
                Vector<Object> row = new Vector<>();
                for (int i = 1; i <= columnCount; i++) {
                    row.add(rs.getObject(i));
                }
                rows.add(row);
            }

            String data = AdminDataJson.toTableJson(columns, rows);
            return ServiceResult.success("Đọc bảng [" + tableName + "] trên node [" + nodeKey
                    + "] thành công (" + rows.size() + " dòng)!", data);
            }
        } catch (SQLException e) {
            // Coordinator là view toàn cụm: khi 1 worker primary tắt thì không đọc được.
            // Fallback: đọc từ 2 standby (mỗi standby giữ dữ liệu cụm của nó).
            if ("COORDINATOR".equals(nodeKey)) {
                ServiceResult fallback = readCoordinatorFromStandbys(tableName);
                if (fallback != null) {
                    return fallback;
                }
            }
            System.err.println("[admin-server] Lỗi đọc bảng [" + tableName + "] trên node [" + nodeKey + "]: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR,
                    "Lỗi đọc bảng [" + tableName + "] trên node [" + nodeKey + "]: " + e.getMessage());
        } catch (Exception e) {
            System.err.println("[admin-server] Lỗi không xác định khi đọc bảng [" + tableName + "]: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi khi đọc bảng: " + e.getMessage());
        }
    }

    /**
     * Fallback cho node COORDINATOR khi 1 worker primary đang tắt: gộp dữ liệu 2 standby.
     * Trả null nếu không đọc được standby nào.
     */
    private ServiceResult readCoordinatorFromStandbys(String tableName) {
        AdminConfig config = AdminConfig.getInstance();
        String[][] nodes = {
                {"WORKER_1_STANDBY", config.getWorker1StandbyUrl()},
                {"WORKER_2_STANDBY", config.getWorker2StandbyUrl()}
        };
        Vector<String> columns = null;
        Vector<Vector<Object>> rows = new Vector<>();
        StringBuilder sources = new StringBuilder();
        for (String[] node : nodes) {
            try (Connection conn = AdminDB.connect(node[1]);
                 PreparedStatement ps = conn.prepareStatement("SELECT * FROM " + tableName + " LIMIT " + MAX_ROWS);
                 ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                int columnCount = meta.getColumnCount();
                if (columns == null) {
                    columns = new Vector<>();
                    for (int i = 1; i <= columnCount; i++) {
                        columns.add(meta.getColumnName(i));
                    }
                }
                while (rs.next()) {
                    Vector<Object> row = new Vector<>();
                    for (int i = 1; i <= columnCount; i++) {
                        row.add(rs.getObject(i));
                    }
                    rows.add(row);
                }
                if (sources.length() > 0) {
                    sources.append(" + ");
                }
                sources.append(node[0]);
            } catch (SQLException ignored) {
            }
        }
        if (columns == null) {
            return null;
        }
        return ServiceResult.success("Đọc bảng [" + tableName + "] trên node [COORDINATOR] từ "
                + sources + " (một worker đang tắt): " + rows.size() + " dòng!",
                AdminDataJson.toTableJson(columns, rows));
    }

    /**
     * Sinh câu SELECT an toàn: bảng và node đều đã được validate whitelist.
     * Với worker primary, lọc theo shard giống AdminService.fetchTableRecords cũ.
     */
    private String buildSelectSql(String nodeKey, String tableName) {
        boolean worker1 = "WORKER_1_PRIMARY".equals(nodeKey);
        boolean worker2 = "WORKER_2_PRIMARY".equals(nodeKey);
        String shardColumn = null;
        if ("accounts".equals(tableName)) {
            shardColumn = "account_id";
        } else if ("transactions".equals(tableName)) {
            shardColumn = "from_account";
        }

        if ((worker1 || worker2) && shardColumn != null) {
            String workerNode = worker1 ? "citus-worker-1" : "citus-worker-2";
            return "SELECT * FROM " + tableName
                    + " WHERE get_shard_id_for_distribution_column('" + tableName + "', " + shardColumn + "::text)"
                    + " IN (SELECT shardid FROM pg_dist_shard_placement WHERE nodename = '" + workerNode + "')"
                    + " LIMIT " + MAX_ROWS;
        }
        return "SELECT * FROM " + tableName + " LIMIT " + MAX_ROWS;
    }

    /**
     * Trên worker primary, dữ liệu nằm trong các bảng shard dạng {@code <table>_<shardid>}.
     * Đọc trực tiếp các bảng này (UNION ALL) để không kích hoạt Citus planner trên worker.
     * Trả null nếu worker không có shard nào của bảng đó.
     */
    private String buildShardUnionSql(Connection conn, String tableName) throws SQLException {
        List<String> shardTables = new ArrayList<>();
        // Dùng catalog + to_regclass (đọc local trên worker, KHÔNG kích hoạt Citus planner):
        // shardid nằm ở pg_dist_shard; bảng vật lý chỉ tồn tại với shard mà worker này giữ.
        String findSql = "SELECT '" + tableName + "_' || s.shardid AS t FROM pg_dist_shard s "
                + "WHERE s.logicalrelid = ?::regclass "
                + "AND to_regclass('" + tableName + "_' || s.shardid) IS NOT NULL "
                + "ORDER BY s.shardid";
        try (PreparedStatement ps = conn.prepareStatement(findSql)) {
            ps.setString(1, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    if (name != null && name.matches("^" + tableName + "_\\d+$")) {
                        shardTables.add(name);
                    }
                }
            }
        }
        if (shardTables.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder("SELECT * FROM (");
        for (int i = 0; i < shardTables.size(); i++) {
            if (i > 0) {
                sb.append(" UNION ALL ");
            }
            sb.append("SELECT * FROM \"").append(shardTables.get(i)).append("\"");
        }
        sb.append(") t LIMIT ").append(MAX_ROWS);
        return sb.toString();
    }

    private String resolveNodeUrl(String nodeKey) {
        AdminConfig config = AdminConfig.getInstance();
        switch (nodeKey) {
            case "WORKER_1_PRIMARY":
                return config.getWorker1PrimaryUrl();
            case "WORKER_1_STANDBY":
                return config.getWorker1StandbyUrl();
            case "WORKER_2_PRIMARY":
                return config.getWorker2PrimaryUrl();
            case "WORKER_2_STANDBY":
                return config.getWorker2StandbyUrl();
            case "COORDINATOR":
            default:
                return config.getCoordinatorUrl();
        }
    }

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
}
