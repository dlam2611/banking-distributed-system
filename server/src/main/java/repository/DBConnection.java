package repository;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;

public class DBConnection {

    private static final HikariDataSource dataSource;

    static {
        Properties props = new Properties();
        try (InputStream input = DBConnection.class.getClassLoader().getResourceAsStream("db.properties")) {
            if (input != null) {
                props.load(input);
            }
        } catch (Exception e) {
            System.err.println("Could not load db.properties, using fallback defaults: " + e.getMessage());
        }

        // Ưu tiên đọc biến môi trường bảo mật trước, fallback qua db.properties
        String host = System.getenv().getOrDefault("DB_HOST", props.getProperty("db.host", "localhost"));
        String port = System.getenv().getOrDefault("DB_PORT", props.getProperty("db.port", "5433"));
        String dbName = System.getenv().getOrDefault("DB_NAME", props.getProperty("db.name", "bankingDB"));
        String user = System.getenv().getOrDefault("DB_USER", props.getProperty("db.username", "postgres"));
        String password = System.getenv().getOrDefault("DB_PASSWORD", props.getProperty("db.password", ""));
        if (password == null || password.isEmpty()) {
            System.err.println("[DBConnection] Thiếu mật khẩu DB: hãy đặt biến môi trường DB_PASSWORD "
                    + "hoặc db.password trong server/src/main/resources/db.properties.");
        }

        String jdbcUrl = String.format("jdbc:postgresql://%s:%s/%s?targetServerType=primary&connectTimeout=5&socketTimeout=15", host, port, dbName);

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(user);
        config.setPassword(password);

        // Cấu hình connection pool tối ưu, chống nghẽn kết nối và rò rỉ socket
        config.setMaximumPoolSize(25);
        config.setMinimumIdle(5);
        config.setIdleTimeout(300000);
        config.setConnectionTimeout(5000);
        config.setMaxLifetime(1800000);
        config.setPoolName("BankServer-HikariPool");

        dataSource = new HikariDataSource(config);
    }

    public static Connection getConnection() throws SQLException {
        return dataSource.getConnection();
    }

    public static void shutdown() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }
}
