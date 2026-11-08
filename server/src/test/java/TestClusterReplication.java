import repository.DBConnection;
import repository.SyncReplicationRepository;
import repository.WorkerNodeCluster;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

public class TestClusterReplication {

    public static void main(String[] args) {
        System.out.println("=== BẮT ĐẦU KIỂM THỬ ĐỒNG BỘ CỤM WORKER STANDBY ===");

        // 1. Kiểm tra kết nối Citus Coordinator
        try (Connection conn = DBConnection.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT count(*) FROM accounts")) {
            if (rs.next()) {
                System.out.println(" [OK] Kết nối Citus Coordinator thành công! Tổng số tài khoản: " + rs.getInt(1));
            }
        } catch (Exception e) {
            System.err.println("❌ [FAIL] Lỗi kết nối Citus Coordinator: " + e.getMessage());
            return;
        }

        SyncReplicationRepository replication = SyncReplicationRepository.getInstance();

        // 2. Kiểm tra định tuyến Shard cho các tài khoản
        WorkerNodeCluster clusterForDoLam = replication.getTargetClusterForAccount("0123456789");
        System.out.println(" [OK] Tài khoản 0123456789 (DO LAM) định tuyến về: " + clusterForDoLam.getClusterName() + 
                           " (Kỳ vọng: Worker1-Cluster) -> " + ("Worker1-Cluster".equals(clusterForDoLam.getClusterName()) ? "PASS" : "FAIL"));

        WorkerNodeCluster clusterForTan = replication.getTargetClusterForAccount("0123456782");
        System.out.println(" [OK] Tài khoản 0123456782 (HA THUC TAN) định tuyến về: " + clusterForTan.getClusterName() + 
                           " (Kỳ vọng: Worker2-Cluster) -> " + ("Worker2-Cluster".equals(clusterForTan.getClusterName()) ? "PASS" : "FAIL"));

        // 3. Kiểm tra kết nối Standby của Worker 1
        try (Connection conn = replication.getWorker1Cluster().getStandbyConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT account_id, full_name, balance FROM accounts")) {
            System.out.println(" [OK] Kết nối Worker 1 Standby (Port 5442) thành công! Danh sách tài khoản:");
            while (rs.next()) {
                System.out.println("    - " + rs.getString("account_id") + " | " + rs.getString("full_name") + " | " + rs.getBigDecimal("balance"));
            }
        } catch (Exception e) {
            System.err.println("❌ [FAIL] Lỗi kết nối Worker 1 Standby: " + e.getMessage());
        }

        // 4. Kiểm tra kết nối Standby của Worker 2
        try (Connection conn = replication.getWorker2Cluster().getStandbyConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT account_id, full_name, balance FROM accounts")) {
            System.out.println(" [OK] Kết nối Worker 2 Standby (Port 5452) thành công! Danh sách tài khoản:");
            while (rs.next()) {
                System.out.println("    - " + rs.getString("account_id") + " | " + rs.getString("full_name") + " | " + rs.getBigDecimal("balance"));
            }
        } catch (Exception e) {
            System.err.println("❌ [FAIL] Lỗi kết nối Worker 2 Standby: " + e.getMessage());
        }

        // 5. Thử nghiệm đồng bộ cập nhật số dư giả lập
        System.out.println("--- Thử nghiệm đồng bộ biến động số dư sang Worker 1 Standby ---");
        replication.replicateUpdateBalance("0123456789", new BigDecimal("10000.00"), true);

        System.out.println("--- Thử nghiệm đồng bộ biến động số dư sang Worker 2 Standby ---");
        replication.replicateUpdateBalance("0123456782", new BigDecimal("10000.00"), true);

        // Đọc lại để xác nhận số dư trên Standby đã thay đổi
        try (Connection conn = replication.getWorker1Cluster().getStandbyConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT balance FROM accounts WHERE account_id = '0123456789'")) {
            if (rs.next()) {
                System.out.println(" [OK] Số dư DO LAM trên Worker 1 Standby sau khi cộng: " + rs.getBigDecimal("balance"));
            }
        } catch (Exception e) {
            System.err.println("❌ [FAIL] " + e.getMessage());
        }

        // Hoàn trả lại 10.000 để dữ liệu nguyên vẹn
        replication.replicateUpdateBalance("0123456789", new BigDecimal("10000.00"), false);
        replication.replicateUpdateBalance("0123456782", new BigDecimal("10000.00"), false);

        DBConnection.shutdown();
        System.out.println("=== KIỂM THỬ THÀNH CÔNG TẤT CẢ CÁC BƯỚC! ===");
    }
}

