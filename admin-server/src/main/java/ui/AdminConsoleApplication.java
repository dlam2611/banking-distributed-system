package ui;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * Điểm khởi động admin console (Swing).
 *
 * <p>Console KHÔNG truy cập DB trực tiếp: nó kết nối TCP tới module admin-server
 * (mặc định {@code 127.0.0.1:8082}, xem {@code client/AdminClient}).
 *
 * <p>Chạy: {@code java -cp ... ui.AdminConsoleApplication}
 */
public class AdminConsoleApplication {

    public static void main(String[] args) {
        try {
            for (UIManager.LookAndFeelInfo info : UIManager.getInstalledLookAndFeels()) {
                if ("Nimbus".equals(info.getName())) {
                    UIManager.setLookAndFeel(info.getClassName());
                    break;
                }
            }
        } catch (Exception ignored) {
            // Nimbus không có cũng không sao, dùng L&F mặc định.
        }

        SwingUtilities.invokeLater(() -> {
            AdminConsoleFrame frame = new AdminConsoleFrame();
            if (frame.isAuthenticated()) {
                frame.setVisible(true);
            } else {
                frame.dispose();
                System.exit(0);
            }
        });
    }
}
