package repository;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import config.AdminConfig;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * Nguồn kết nối DB của admin-server.
 *
 * <ul>
 *     <li>{@link #getConnection()}: lấy connection từ Hikari pool trỏ tới Citus coordinator (5433).</li>
 *     <li>{@link #connect(String)}: mở connection trực tiếp bằng DriverManager tới worker/standby
 *         (dùng khi cần kết nối tới node không nằm trong pool).</li>
 * </ul>
 *
 * <p>Pool khởi tạo lazy (chỉ khi có request đầu tiên) và cấu hình {@code initializationFailTimeout=-1}
 * để server vẫn khởi động được khi DB coordinator chưa sẵn sàng — lúc đó lỗi sẽ nổi lên ở
 * {@code getConnection()} dưới dạng {@link SQLException} để tầng service trả lỗi cho client.</p>
 */
public final class AdminDB {

    private static final AdminConfig CONFIG = AdminConfig.getInstance();

    private static volatile HikariDataSource dataSource;

    private AdminDB() {
    }

    /**
     * Lấy connection tới citus coordinator từ pool Hikari.
     */
    public static Connection getConnection() throws SQLException {
        return dataSource().getConnection();
    }

    /**
     * Mở connection trực tiếp bằng DriverManager tới một JDBC URL bất kỳ (worker primary/standby).
     * Caller phải tự đóng connection (try-with-resources).
     */
    public static Connection connect(String jdbcUrl) throws SQLException {
        if (jdbcUrl == null || jdbcUrl.trim().isEmpty()) {
            throw new SQLException("JDBC URL rỗng, không thể kết nối!");
        }
        return DriverManager.getConnection(jdbcUrl.trim(), CONFIG.getDbUser(), CONFIG.getDbPassword());
    }

    public static String getCoordinatorUrl() {
        return CONFIG.getCoordinatorUrl();
    }

    public static void shutdown() {
        HikariDataSource ds = dataSource;
        if (ds != null && !ds.isClosed()) {
            try {
                ds.close();
                System.out.println("[AdminDB] Đã đóng Hikari pool 'AdminServer-HikariPool'.");
            } catch (Exception e) {
                System.err.println("[AdminDB] Lỗi khi đóng pool: " + e.getMessage());
            }
        }
        dataSource = null;
    }

    private static HikariDataSource dataSource() {
        HikariDataSource ds = dataSource;
        if (ds == null) {
            synchronized (AdminDB.class) {
                ds = dataSource;
                if (ds == null) {
                    ds = createDataSource();
                    dataSource = ds;
                }
            }
        }
        return ds;
    }

    private static HikariDataSource createDataSource() {
        String jdbcUrl = CONFIG.getCoordinatorUrl()
                + "?targetServerType=primary&connectTimeout=5&socketTimeout=15";

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(CONFIG.getDbUser());
        config.setPassword(CONFIG.getDbPassword());
        config.setMaximumPoolSize(20);
        config.setMinimumIdle(5);
        config.setConnectionTimeout(5000);
        config.setIdleTimeout(300000);
        config.setMaxLifetime(1800000);
        config.setPoolName("AdminServer-HikariPool");
        // Không chặn khởi động server khi coordinator chưa lên; lỗi sẽ hiện ở getConnection()
        config.setInitializationFailTimeout(-1);

        System.out.println("[AdminDB] Khởi tạo Hikari pool 'AdminServer-HikariPool' -> " + jdbcUrl);
        return new HikariDataSource(config);
    }
}
