import config.AdminConfig;
import network.AdminServer;
import repository.AdminDB;
import repository.AdminSchemaInitializer;
import service.AdminSyncRecoveryDaemon;

/**
 * Điểm khởi chạy admin server (default package, giống BankServer của module server).
 *
 * Thứ tự khởi động:
 *   1. Đọc cấu hình (admin-db.properties + env override), cổng lấy từ arg[0] nếu có.
 *   2. AdminSchemaInitializer.initialize() — tạo bảng + seed admin mặc định (không crash server).
 *   3. AdminSyncRecoveryDaemon.start() — replay outbox PENDING định kỳ.
 *   4. Đăng ký shutdown hook: daemon stop + AdminDB.shutdown().
 *   5. AdminServer.start() — TCP accept loop.
 */
public class AdminServerApplication {

    private static final int DEFAULT_ADMIN_PORT = 8082;

    public static void main(String[] args) {
        int port = DEFAULT_ADMIN_PORT;
        try {
            port = AdminConfig.getInstance().getAdminPort();
        } catch (Exception e) {
            System.err.println("[admin-server] Không đọc được cấu hình admin-db.properties: " + e.getMessage());
            System.err.println("[admin-server] Sử dụng cổng mặc định " + DEFAULT_ADMIN_PORT + ".");
        }

        if (args != null && args.length > 0 && args[0] != null && !args[0].trim().isEmpty()) {
            try {
                port = Integer.parseInt(args[0].trim());
            } catch (NumberFormatException e) {
                System.err.println("[admin-server] Tham số cổng không hợp lệ [" + args[0]
                        + "] - sử dụng cổng " + port + ".");
            }
        }

        String serverId = "admin-server-" + port;
        System.out.println("========================================================");
        System.out.println("[admin-server] Khởi động máy chủ quản trị [" + serverId + "] trên cổng " + port + "...");
        System.out.println("========================================================");

        // 1. Khởi tạo schema coordinator + standby và seed tài khoản admin mặc định
        AdminSchemaInitializer schemaInitializer = new AdminSchemaInitializer();
        try {
            schemaInitializer.initialize();
        } catch (Exception e) {
            System.err.println("[admin-server] Lỗi khởi tạo schema (server vẫn tiếp tục chạy): " + e.getMessage());
        }

        // 2. Tiến trình đồng bộ bù outbox PENDING → standby
        AdminSyncRecoveryDaemon syncRecoveryDaemon = new AdminSyncRecoveryDaemon();
        syncRecoveryDaemon.start();

        // 2b. Tiến trình tự động đối soát + sửa lệch coordinator ↔ standby (accounts + transactions)
        service.AdminReconcileDaemon reconcileDaemon = new service.AdminReconcileDaemon();
        reconcileDaemon.start();

        // 3. Dọn tài nguyên khi tắt server
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("[admin-server] Đang tắt máy chủ quản trị [" + serverId + "]...");
            syncRecoveryDaemon.stop();
            reconcileDaemon.stop();
            AdminDB.shutdown();
            System.out.println("[admin-server] Đã dọn dẹp tài nguyên admin server.");
        }, "admin-server-shutdown"));

        // 4. Mở cổng TCP trong luồng nền (start() là accept loop blocking)
        AdminServer server = new AdminServer(serverId, port);
        Thread serverThread = new Thread(server::start, "admin-server-tcp");
        serverThread.setDaemon(false);
        serverThread.start();

        // 5. Chờ cổng TCP thực sự lắng nghe rồi mới mở GUI (tránh "Connection refused" khi bấm quá sớm)
        boolean portReady = waitForPort(port, 10000);
        if (!portReady) {
            System.err.println("[admin-server] Cổng " + port + " chưa sẵn sàng sau 10s; vẫn mở giao diện để xem trạng thái.");
        }

        // 6. Mở luôn giao diện Admin Console: chỉ cần chạy AdminServerApplication là có cả server + UI
        javax.swing.SwingUtilities.invokeLater(() -> {
            try {
                for (javax.swing.UIManager.LookAndFeelInfo info : javax.swing.UIManager.getInstalledLookAndFeels()) {
                    if ("Nimbus".equals(info.getName())) {
                        javax.swing.UIManager.setLookAndFeel(info.getClassName());
                        break;
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                ui.AdminConsoleFrame frame = new ui.AdminConsoleFrame();
                if (frame.isAuthenticated()) {
                    frame.setVisible(true);
                } else {
                    frame.dispose();
                }
            } catch (Throwable t) {
                System.err.println("[admin-server] Không mở được Admin Console: " + t.getMessage());
            }
        });
    }

    /** Chờ tới khi cổng TCP của admin server thực sự lắng nghe (tối đa timeoutMs). */
    private static boolean waitForPort(int port, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try (java.net.Socket socket = new java.net.Socket()) {
                socket.connect(new java.net.InetSocketAddress("127.0.0.1", port), 300);
                return true;
            } catch (Exception ignored) {
                try {
                    Thread.sleep(150L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }
}
