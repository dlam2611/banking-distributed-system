package repository;

import java.math.BigDecimal;
import java.sql.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class SyncRecoveryManager {

    private final WorkerNodeCluster cluster;
    private final ScheduledExecutorService scheduler;

    public SyncRecoveryManager(WorkerNodeCluster cluster) {
        this.cluster = cluster;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "SyncRecovery-" + cluster.getClusterName());
            t.setDaemon(true);
            return t;
        });
    }

    public void startAutoRecoveryDaemon() {
        // Cứ mỗi 10 giây thăm dò xem Primary Node đã sống lại chưa
        scheduler.scheduleWithFixedDelay(this::checkAndRecoverPrimary, 5, 10, TimeUnit.SECONDS);
    }

    private void checkAndRecoverPrimary() {
        if (!cluster.isPrimaryAlive()) {
            try (Connection testConn = cluster.getPrimaryConnection()) {
                System.out.println("[" + cluster.getClusterName() + "] PHÁT HIỆN PRIMARY ĐÃ HỒI PHỤC! Đang tiến hành đồng bộ bù từ Standby sang Primary...");
                syncFromStandbyToPrimary();
                cluster.setPrimaryAlive(true);
            } catch (SQLException ignored) {
                // Primary vẫn chưa mở lại
            }
        }
    }

    private void syncFromStandbyToPrimary() {
        String selectStandby = "SELECT account_id, balance, status FROM accounts";
        String updatePrimary = "UPDATE accounts SET balance = ?, status = ? WHERE account_id = ?";

        try (Connection standbyConn = cluster.getStandbyConnection();
             Connection primaryConn = cluster.getPrimaryConnection();
             Statement stmt = standbyConn.createStatement();
             ResultSet rs = stmt.executeQuery(selectStandby);
             PreparedStatement ps = primaryConn.prepareStatement(updatePrimary)) {

            primaryConn.setAutoCommit(false);
            int count = 0;
            while (rs.next()) {
                ps.setBigDecimal(1, rs.getBigDecimal("balance"));
                ps.setString(2, rs.getString("status"));
                ps.setString(3, rs.getString("account_id"));
                ps.addBatch();
                count++;
            }
            ps.executeBatch();
            primaryConn.commit();
            System.out.println("[" + cluster.getClusterName() + "] ĐÃ ĐỒNG BỘ BÙ THÀNH CÔNG " + count + " tài khoản từ Standby về Primary!");

        } catch (SQLException e) {
            System.err.println("[" + cluster.getClusterName() + "] Lỗi khi đồng bộ bù sang Primary: " + e.getMessage());
        }
    }

    public void stop() {
        scheduler.shutdownNow();
    }
}
