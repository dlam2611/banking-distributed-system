package repository;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

public class WorkerNodeCluster {
    private final String clusterName;
    private final String primaryUrl;
    private final String standbyUrl;
    private final String user;
    private final String password;

    private volatile boolean isPrimaryAlive = true;

    public WorkerNodeCluster(String clusterName, String primaryUrl, String standbyUrl, String user, String password) {
        this.clusterName = clusterName;
        this.primaryUrl = primaryUrl;
        this.standbyUrl = standbyUrl;
        this.user = user;
        this.password = password;
    }

    public Connection getActiveConnection() throws SQLException {
        if (isPrimaryAlive) {
            try {
                Connection conn = DriverManager.getConnection(primaryUrl, user, password);
                return conn;
            } catch (SQLException e) {
                System.err.println("[" + clusterName + "] CẢNH BÁO: Primary Node không thể kết nối! Đang tự động chuyển sang Standby...");
                isPrimaryAlive = false;
            }
        }

        // Tự động chuyển đổi dự phòng (Failover) sang Standby
        return DriverManager.getConnection(standbyUrl, user, password);
    }

    public Connection getPrimaryConnection() throws SQLException {
        return DriverManager.getConnection(primaryUrl, user, password);
    }

    public Connection getStandbyConnection() throws SQLException {
        return DriverManager.getConnection(standbyUrl, user, password);
    }

    public boolean isPrimaryAlive() {
        return isPrimaryAlive;
    }

    public void setPrimaryAlive(boolean alive) {
        this.isPrimaryAlive = alive;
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
}

