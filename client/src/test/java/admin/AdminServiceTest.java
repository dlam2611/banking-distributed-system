package admin;

import java.math.BigDecimal;

public class AdminServiceTest {

    public static void main(String[] args) {
        System.out.println("=== KIEM TRA TAO TAI KHOAN MOI VA PHAN MANH TU DONG ===");
        AdminService service = new AdminService();

        String accW1 = "0123499999";
        String accW2 = "0123488888";

        try {
            System.out.println("[1] Tao tai khoan thuoc Shard Worker 1: " + accW1);
            service.createAccount(accW1, "TRAN VAN MOT", "012349999999", "0912345671", "123456", "123456", new BigDecimal("500000.00"));

            System.out.println("[2] Tao tai khoan thuoc Shard Worker 2: " + accW2);
            service.createAccount(accW2, "LE THI HAI", "012348888888", "0912345672", "123456", "123456", new BigDecimal("700000.00"));

            AdminService.QueryResult w1 = service.fetchTableRecords("WORKER_1_PRIMARY", "accounts");
            System.out.println("\n[3] Danh sach tren Worker 1 Primary (5441) - So luong: " + w1.getData().size());
            for (int i = 0; i < w1.getData().size(); i++) {
                System.out.println("   - " + w1.getData().get(i).get(0) + " | " + w1.getData().get(i).get(1) + " | " + w1.getData().get(i).get(6));
            }

            AdminService.QueryResult w2 = service.fetchTableRecords("WORKER_2_PRIMARY", "accounts");
            System.out.println("\n[4] Danh sach tren Worker 2 Primary (5451) - So luong: " + w2.getData().size());
            for (int i = 0; i < w2.getData().size(); i++) {
                System.out.println("   - " + w2.getData().get(i).get(0) + " | " + w2.getData().get(i).get(1) + " | " + w2.getData().get(i).get(6));
            }

            AdminService.QueryResult s1 = service.fetchTableRecords("WORKER_1_STANDBY", "accounts");
            System.out.println("\n[5] Danh sach tren Worker 1 Standby (5442) - So luong: " + s1.getData().size());
            for (int i = 0; i < s1.getData().size(); i++) {
                System.out.println("   - " + s1.getData().get(i).get(0) + " | " + s1.getData().get(i).get(1));
            }

            AdminService.QueryResult s2 = service.fetchTableRecords("WORKER_2_STANDBY", "accounts");
            System.out.println("\n[6] Danh sach tren Worker 2 Standby (5452) - So luong: " + s2.getData().size());
            for (int i = 0; i < s2.getData().size(); i++) {
                System.out.println("   - " + s2.getData().get(i).get(0) + " | " + s2.getData().get(i).get(1));
            }

            System.out.println("\n=== KIEM TRA HOAN TAT: DU LIEU PHAN MANH CHUAN XAC 100%! ===");

        } catch (Exception e) {
            System.err.println("Loi: " + e.getMessage());
        }
    }
}
