package repository;

import config.AdminConfig;
import model.AdminUser;
import org.mindrot.jbcrypt.BCrypt;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

/**
 * Khởi tạo schema cho module admin-server (idempotent, chạy lúc start server).
 *
 * <ol>
 *     <li>Tạo các bảng chỉ nằm trên coordinator: {@code admin_users}, {@code admin_audit_logs},
 *         {@code system_access_logs}, {@code admin_sync_outbox} (+ index).</li>
 *     <li>Seed tài khoản admin mặc định (BCrypt) nếu {@code admin_users} rỗng.</li>
 *     <li>Tạo bảng cho 2 node standby: {@code accounts}, {@code transactions}, {@code admin_sync_applied}.</li>
 * </ol>
 *
 * <p>Mọi lỗi chỉ được log ra stderr, KHÔNG ném exception để server vẫn khởi động được
 * (ví dụ coordinator chưa lên kịp thì admin server vẫn sống, các request sau sẽ báo lỗi kết nối).</p>
 */
public class AdminSchemaInitializer {

    private final AdminConfig config = AdminConfig.getInstance();

    private static final String DDL_ADMIN_USERS = """
            CREATE TABLE IF NOT EXISTS admin_users (
                admin_id VARCHAR(36) PRIMARY KEY,
                username VARCHAR(64) UNIQUE NOT NULL,
                password VARCHAR(255) NOT NULL,
                full_name VARCHAR(100) NOT NULL,
                role VARCHAR(20) NOT NULL DEFAULT 'ADMIN',
                status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                last_login_at TIMESTAMP NULL
            )
            """;

    private static final String DDL_ADMIN_AUDIT_LOGS = """
            CREATE TABLE IF NOT EXISTS admin_audit_logs (
                log_id VARCHAR(36) PRIMARY KEY,
                admin_id VARCHAR(36),
                admin_username VARCHAR(64),
                action VARCHAR(64) NOT NULL,
                target VARCHAR(100),
                detail TEXT,
                status VARCHAR(20),
                client_ip VARCHAR(64),
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            )
            """;

    private static final String DDL_ADMIN_AUDIT_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_admin_audit_created ON admin_audit_logs (created_at DESC)";

    private static final String DDL_SYSTEM_ACCESS_LOGS = """
            CREATE TABLE IF NOT EXISTS system_access_logs (
                log_id VARCHAR(36) PRIMARY KEY,
                client_ip VARCHAR(64),
                server_node VARCHAR(64),
                command VARCHAR(64),
                routing_key VARCHAR(64),
                status VARCHAR(32),
                message TEXT,
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            )
            """;

    private static final String DDL_SYSTEM_ACCESS_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_access_logs_created ON system_access_logs (created_at DESC)";

    private static final String DDL_SYNC_OUTBOX = """
            CREATE TABLE IF NOT EXISTS admin_sync_outbox (
                sync_id VARCHAR(36) PRIMARY KEY,
                operation VARCHAR(32) NOT NULL,
                account_id VARCHAR(20),
                target_cluster VARCHAR(20) NOT NULL,
                payload TEXT,
                status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                attempts INT NOT NULL DEFAULT 0,
                last_error TEXT,
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            )
            """;

    private static final String DDL_SYNC_OUTBOX_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_sync_outbox_status ON admin_sync_outbox (status, created_at)";

    // ---------- standby ----------

    private static final String DDL_STANDBY_ACCOUNTS = """
            CREATE TABLE IF NOT EXISTS accounts (
                account_id VARCHAR(50) NOT NULL,
                full_name VARCHAR(100) NOT NULL,
                cccd VARCHAR(20) NOT NULL,
                phone VARCHAR(20) NOT NULL,
                password VARCHAR(255) NOT NULL,
                pin VARCHAR(255) NOT NULL,
                balance NUMERIC(15, 2) DEFAULT 0.00 CHECK (balance >= 0),
                status VARCHAR(20) DEFAULT 'ACTIVE',
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                failed_pin_attempts INT DEFAULT 0,
                pin_locked_until TIMESTAMP NULL,
                failed_login_attempts INT DEFAULT 0,
                login_locked_until TIMESTAMP NULL,
                CONSTRAINT pk_accounts PRIMARY KEY (account_id)
            )
            """;

    private static final String DDL_STANDBY_TRANSACTIONS = """
            CREATE TABLE IF NOT EXISTS transactions (
                transaction_id VARCHAR(64) NOT NULL,
                from_account VARCHAR(20) NOT NULL,
                to_account VARCHAR(20) NOT NULL,
                amount NUMERIC(15, 2) NOT NULL CHECK (amount > 0),
                transaction_type VARCHAR(20) NOT NULL,
                status VARCHAR(20) NOT NULL,
                description TEXT,
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                CONSTRAINT pk_transactions PRIMARY KEY (transaction_id, from_account)
            )
            """;

    private static final String DDL_STANDBY_SYNC_APPLIED = """
            CREATE TABLE IF NOT EXISTS admin_sync_applied (
                sync_id VARCHAR(36) PRIMARY KEY,
                applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            )
            """;

    /**
     * Chạy toàn bộ quá trình khởi tạo schema. Không ném exception.
     */
    public void initialize() {
        System.out.println("[AdminSchema] === BẮT ĐẦU KHỞI TẠO SCHEMA CHO ADMIN SERVER ===");
        try {
            initializeCoordinatorSchema();
        } catch (Throwable t) {
            System.err.println("[AdminSchema] (Lỗi khởi tạo schema coordinator: " + t.getMessage() + ")");
        }
        try {
            seedDefaultAdmin();
        } catch (Throwable t) {
            System.err.println("[AdminSchema] (Lỗi seed tài khoản admin mặc định: " + t.getMessage() + ")");
        }
        try {
            initializeStandbySchemas();
        } catch (Throwable t) {
            System.err.println("[AdminSchema] (Lỗi khởi tạo schema standby: " + t.getMessage() + ")");
        }
        System.out.println("[AdminSchema] === KẾT THÚC KHỞI TẠO SCHEMA CHO ADMIN SERVER ===");
    }

    // ============================ coordinator ============================

    private void initializeCoordinatorSchema() {
        System.out.println("[AdminSchema] (1/3) Tạo bảng coordinator tại " + AdminDB.getCoordinatorUrl());

        List<String> statements = List.of(
                DDL_ADMIN_USERS,
                DDL_ADMIN_AUDIT_LOGS,
                DDL_ADMIN_AUDIT_INDEX,
                DDL_SYSTEM_ACCESS_LOGS,
                DDL_SYSTEM_ACCESS_INDEX,
                DDL_SYNC_OUTBOX,
                DDL_SYNC_OUTBOX_INDEX
        );

        try (Connection conn = AdminDB.getConnection();
             Statement st = conn.createStatement()) {
            for (String sql : statements) {
                st.execute(sql.trim());
            }
            System.out.println("[AdminSchema]   -> ĐÃ TẠO ĐỦ 4 BẢNG COORDINATOR: admin_users, admin_audit_logs, "
                    + "system_access_logs, admin_sync_outbox (+ 3 index) THÀNH CÔNG!");
        } catch (SQLException e) {
            System.err.println("[AdminSchema] (Không kết nối được coordinator " + AdminDB.getCoordinatorUrl()
                    + " để tạo bảng: " + e.getMessage() + ")");
        }
    }

    private void seedDefaultAdmin() {
        System.out.println("[AdminSchema] (2/3) Kiểm tra và seed tài khoản admin mặc định");

        AdminUserRepository userRepository = new AdminUserRepository();
        int existing = userRepository.countAll();
        if (existing > 0) {
            System.out.println("[AdminSchema]   -> Đã có " + existing + " tài khoản admin, BỎ QUA seed mặc định.");
            return;
        }

        String username = config.getDefaultAdminUsername();
        String password = config.getDefaultAdminPassword();
        String fullName = config.getDefaultAdminFullName();

        AdminUser admin = new AdminUser();
        admin.setAdminId(UUID.randomUUID().toString());
        admin.setUsername(username);
        admin.setPassword(BCrypt.hashpw(password, BCrypt.gensalt(12)));
        admin.setFullName(fullName);
        admin.setRole(AdminUser.ROLE_ADMIN);
        admin.setStatus(AdminUser.STATUS_ACTIVE);

        try {
            if (userRepository.insert(admin)) {
                System.out.println("[AdminSchema]   -> ĐÃ TẠO TÀI KHOẢN ADMIN MẶC ĐỊNH [" + username
                        + "] (role=ADMIN, status=ACTIVE) THÀNH CÔNG!");
            } else {
                System.err.println("[AdminSchema] (Không tạo được tài khoản admin mặc định [" + username + "])");
            }
        } catch (SQLException e) {
            System.err.println("[AdminSchema] (Lỗi tạo tài khoản admin mặc định [" + username + "]: "
                    + e.getMessage() + ")");
        }
    }

    // ============================ standby ============================

    private void initializeStandbySchemas() {
        System.out.println("[AdminSchema] (3/3) Tạo bảng cho 2 node standby");

        List<String> statements = List.of(
                DDL_STANDBY_ACCOUNTS,
                DDL_STANDBY_TRANSACTIONS,
                DDL_STANDBY_SYNC_APPLIED
        );

        for (WorkerCluster cluster : new AdminClusterRepository().getClusters()) {
            String standbyNode = cluster.getStandbyNodeName();
            try (Connection conn = cluster.getStandbyConnection();
                 Statement st = conn.createStatement()) {
                for (String sql : statements) {
                    st.execute(sql.trim());
                }
                System.out.println("[AdminSchema]   -> ĐÃ TẠO ĐỦ BẢNG accounts, transactions, admin_sync_applied "
                        + "TRÊN [" + standbyNode + "] THÀNH CÔNG!");
            } catch (SQLException e) {
                System.err.println("[AdminSchema] (Lỗi tạo bảng trên " + standbyNode
                        + " tại " + cluster.getStandbyUrl() + ": " + e.getMessage() + ")");
            }
        }
    }
}
