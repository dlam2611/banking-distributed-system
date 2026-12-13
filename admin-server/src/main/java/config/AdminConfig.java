package config;

import java.io.InputStream;
import java.util.Properties;

/**
 * Cấu hình của module admin-server.
 *
 * <p>Đọc file {@code admin-db.properties} trong classpath, sau đó ưu tiên ghi đè bằng biến môi trường
 * (giống cách {@code server.repository.DBConnection} xử lý). Singleton, khởi tạo một lần duy nhất
 * khi class được nạp lần đầu.</p>
 *
 * <p>Thứ tự ưu tiên: biến môi trường → admin-db.properties → giá trị mặc định trong code.</p>
 */
public final class AdminConfig {

    private static final String CONFIG_FILE = "admin-db.properties";

    private static final AdminConfig INSTANCE = new AdminConfig();

    private final Properties props = new Properties();

    private final String dbHost;
    private final int dbPort;
    private final String dbName;
    private final String dbUser;
    private final String dbPassword;
    private final boolean replicationEnabled;

    private final int worker1PrimaryPort;
    private final int worker1StandbyPort;
    private final int worker2PrimaryPort;
    private final int worker2StandbyPort;

    private final String adminHost;
    private final int adminPort;
    private final int sessionTimeoutMinutes;
    private final int syncRetrySeconds;

    private final String defaultAdminUsername;
    private final String defaultAdminPassword;
    private final String defaultAdminFullName;

    private final String coordinatorUrl;
    private final String worker1PrimaryUrl;
    private final String worker1StandbyUrl;
    private final String worker2PrimaryUrl;
    private final String worker2StandbyUrl;

    private AdminConfig() {
        try (InputStream input = AdminConfig.class.getClassLoader().getResourceAsStream(CONFIG_FILE)) {
            if (input != null) {
                props.load(input);
            } else {
                System.err.println("[AdminConfig] Không tìm thấy " + CONFIG_FILE + " trong classpath, dùng giá trị mặc định.");
            }
        } catch (Exception e) {
            System.err.println("[AdminConfig] Không đọc được " + CONFIG_FILE + ", dùng giá trị mặc định: " + e.getMessage());
        }

        // Ưu tiên biến môi trường trước, fallback sang file cấu hình
        this.dbHost = env("DB_HOST", props.getProperty("db.host", "127.0.0.1"));
        this.dbPort = envInt("DB_PORT", props.getProperty("db.port", "5433"));
        this.dbName = env("DB_NAME", props.getProperty("db.name", "bankingDB"));
        this.dbUser = env("DB_USER", props.getProperty("db.username", "postgres"));
        this.dbPassword = env("DB_PASSWORD", props.getProperty("db.password", ""));

        this.replicationEnabled = envBool("DB_REPLICATION_ENABLED", props.getProperty("db.replication.enabled", "true"));

        this.worker1PrimaryPort = propInt("db.worker1.primary.port", 5441);
        this.worker1StandbyPort = propInt("db.worker1.standby.port", 5442);
        this.worker2PrimaryPort = propInt("db.worker2.primary.port", 5451);
        this.worker2StandbyPort = propInt("db.worker2.standby.port", 5452);

        this.adminHost = env("ADMIN_SERVER_HOST", props.getProperty("admin.server.host", "127.0.0.1"));
        this.adminPort = envInt("ADMIN_SERVER_PORT", props.getProperty("admin.server.port", "8082"));
        this.sessionTimeoutMinutes = envInt("ADMIN_SESSION_TIMEOUT_MINUTES",
                props.getProperty("admin.session.timeout.minutes", "60"));
        this.syncRetrySeconds = propInt("admin.sync.retry.seconds", 15);

        this.defaultAdminUsername = env("ADMIN_DEFAULT_USERNAME", props.getProperty("admin.default.username", "admin"));
        this.defaultAdminPassword = env("ADMIN_DEFAULT_PASSWORD", props.getProperty("admin.default.password", "admin123"));
        this.defaultAdminFullName = props.getProperty("admin.default.fullname", "System Administrator");

        this.coordinatorUrl = buildUrl(dbPort);
        this.worker1PrimaryUrl = buildUrl(worker1PrimaryPort);
        this.worker1StandbyUrl = buildUrl(worker1StandbyPort);
        this.worker2PrimaryUrl = buildUrl(worker2PrimaryPort);
        this.worker2StandbyUrl = buildUrl(worker2StandbyPort);

        System.out.println("[AdminConfig] Đã nạp cấu hình " + CONFIG_FILE
                + " (coordinator=" + coordinatorUrl
                + ", replication=" + replicationEnabled
                + ", admin=" + adminHost + ":" + adminPort + ")");
    }

    public static AdminConfig getInstance() {
        return INSTANCE;
    }

    // ============================ getters ============================

    public String getDbHost() {
        return dbHost;
    }

    public int getDbPort() {
        return dbPort;
    }

    public String getDbName() {
        return dbName;
    }

    public String getDbUser() {
        return dbUser;
    }

    public String getDbPassword() {
        return dbPassword;
    }

    public boolean isReplicationEnabled() {
        return replicationEnabled;
    }

    public int getWorker1PrimaryPort() {
        return worker1PrimaryPort;
    }

    public int getWorker1StandbyPort() {
        return worker1StandbyPort;
    }

    public int getWorker2PrimaryPort() {
        return worker2PrimaryPort;
    }

    public int getWorker2StandbyPort() {
        return worker2StandbyPort;
    }

    public String getAdminHost() {
        return adminHost;
    }

    public int getAdminPort() {
        return adminPort;
    }

    public int getSessionTimeoutMinutes() {
        return sessionTimeoutMinutes;
    }

    public int getSyncRetrySeconds() {
        return syncRetrySeconds;
    }

    public String getDefaultAdminUsername() {
        return defaultAdminUsername;
    }

    public String getDefaultAdminPassword() {
        return defaultAdminPassword;
    }

    public String getDefaultAdminFullName() {
        return defaultAdminFullName;
    }

    public String getCoordinatorUrl() {
        return coordinatorUrl;
    }

    public String getWorker1PrimaryUrl() {
        return worker1PrimaryUrl;
    }

    public String getWorker1StandbyUrl() {
        return worker1StandbyUrl;
    }

    public String getWorker2PrimaryUrl() {
        return worker2PrimaryUrl;
    }

    public String getWorker2StandbyUrl() {
        return worker2StandbyUrl;
    }

    /** Cổng TCP của bank server số 1 (không cấu hình được, cố định theo hệ thống). */
    public int getBankServer1Port() {
        return 8080;
    }

    /** Cổng TCP của bank server số 2 (không cấu hình được, cố định theo hệ thống). */
    public int getBankServer2Port() {
        return 8081;
    }

    /** Cổng TCP của load balancer (không cấu hình được, cố định theo hệ thống). */
    public int getLoadBalancerPort() {
        return 9000;
    }

    // ============================ helpers ============================

    private String buildUrl(int port) {
        return String.format("jdbc:postgresql://%s:%d/%s", dbHost, port, dbName);
    }

    private String env(String name, String fallback) {
        String value = System.getenv(name);
        return (value != null && !value.trim().isEmpty()) ? value.trim() : fallback;
    }

    private int envInt(String name, String fallback) {
        String raw = env(name, fallback);
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception e) {
            System.err.println("[AdminConfig] Giá trị không hợp lệ cho " + name + "='" + raw + "', dùng mặc định.");
            try {
                return Integer.parseInt(fallback.trim());
            } catch (Exception ignored) {
                return 0;
            }
        }
    }

    private boolean envBool(String name, String fallback) {
        String raw = env(name, fallback);
        return Boolean.parseBoolean(raw.trim());
    }

    private int propInt(String key, int fallback) {
        String raw = props.getProperty(key);
        if (raw == null || raw.trim().isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            System.err.println("[AdminConfig] Giá trị không hợp lệ cho " + key + "='" + raw
                    + "', dùng mặc định " + fallback + ".");
            return fallback;
        }
    }
}
