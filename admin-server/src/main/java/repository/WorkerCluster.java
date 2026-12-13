package repository;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * Một cụm worker gồm 1 node primary và 1 node standby tương ứng.
 *
 * <p>Khác với {@code server.repository.WorkerNodeCluster}, class này KHÔNG tự failover khi
 * primary chết: admin-server cần biết chính xác node nào đang được hỏi (status/reconcile phải
 * phân biệt primary vs standby), nên mỗi method trả connection đúng node được yêu cầu.</p>
 */
public class WorkerCluster {

    private final String clusterName;
    private final String primaryUrl;
    private final String standbyUrl;
    private final String user;
    private final String password;

    public WorkerCluster(String clusterName, String primaryUrl, String standbyUrl, String user, String password) {
        this.clusterName = clusterName;
        this.primaryUrl = primaryUrl;
        this.standbyUrl = standbyUrl;
        this.user = user;
        this.password = password;
    }

    public Connection getPrimaryConnection() throws SQLException {
        return DriverManager.getConnection(primaryUrl, user, password);
    }

    public Connection getStandbyConnection() throws SQLException {
        return DriverManager.getConnection(standbyUrl, user, password);
    }

    public String getClusterName() {
        return clusterName;
    }

    public String getPrimaryUrl() {
        return primaryUrl;
    }

    public String getStandbyUrl() {
        return standbyUrl;
    }

    /**
     * @return {@code "WORKER_1_STANDBY"} nếu là cụm worker 1, {@code "WORKER_2_STANDBY"} nếu là cụm worker 2.
     */
    public String getStandbyNodeName() {
        return isWorker2() ? "WORKER_2_STANDBY" : "WORKER_1_STANDBY";
    }

    /** Tên node primary tương ứng, dùng cho báo cáo cluster status. */
    public String getPrimaryNodeName() {
        return isWorker2() ? "WORKER_2_PRIMARY" : "WORKER_1_PRIMARY";
    }

    private boolean isWorker2() {
        String name = clusterName != null ? clusterName : standbyUrl;
        return name != null && name.contains("2");
    }

    @Override
    public String toString() {
        return "WorkerCluster{" + clusterName + ", primary=" + primaryUrl + ", standby=" + standbyUrl + '}';
    }
}
