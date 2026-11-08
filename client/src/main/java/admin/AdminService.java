package admin;

import org.mindrot.jbcrypt.BCrypt;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.Vector;

public class AdminService {

    private final String dbUser;
    private final String dbPass;
    private final String urlCoordinator;
    private final String urlWorker1Primary;
    private final String urlWorker1Standby;
    private final String urlWorker2Primary;
    private final String urlWorker2Standby;

    private static final Set<String> ALLOWED_CONTAINERS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "citus_worker_1",
            "citus_worker_2",
            "citus_worker_1_standby",
            "citus_worker_2_standby",
            "citus_coordinator"
    )));

    private static final Set<String> ALLOWED_TABLES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "accounts",
            "transactions",
            "idempotency_keys",
            "system_access_logs"
    )));

    public AdminService() {
        Properties props = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("admin-db.properties")) {
            if (in != null) {
                props.load(in);
            }
        } catch (Exception ignored) {}

        this.dbUser = System.getenv("DB_USER") != null ? System.getenv("DB_USER") : props.getProperty("db.user", "postgres");
        this.dbPass = System.getenv("DB_PASSWORD") != null ? System.getenv("DB_PASSWORD") : props.getProperty("db.password", "");

        this.urlCoordinator = System.getenv("DB_COORDINATOR_URL") != null ? System.getenv("DB_COORDINATOR_URL") : props.getProperty("db.coordinator.url", "");
        this.urlWorker1Primary = System.getenv("DB_WORKER1_PRIMARY_URL") != null ? System.getenv("DB_WORKER1_PRIMARY_URL") : props.getProperty("db.worker1.primary.url", "");
        this.urlWorker1Standby = System.getenv("DB_WORKER1_STANDBY_URL") != null ? System.getenv("DB_WORKER1_STANDBY_URL") : props.getProperty("db.worker1.standby.url", "");
        this.urlWorker2Primary = System.getenv("DB_WORKER2_PRIMARY_URL") != null ? System.getenv("DB_WORKER2_PRIMARY_URL") : props.getProperty("db.worker2.primary.url", "");
        this.urlWorker2Standby = System.getenv("DB_WORKER2_STANDBY_URL") != null ? System.getenv("DB_WORKER2_STANDBY_URL") : props.getProperty("db.worker2.standby.url", "");
    }

    public Connection getConnection(String nodeKey) throws SQLException {
        String url;
        if ("WORKER_1_PRIMARY".equalsIgnoreCase(nodeKey)) {
            url = urlWorker1Primary;
        } else if ("WORKER_1_STANDBY".equalsIgnoreCase(nodeKey)) {
            url = urlWorker1Standby;
        } else if ("WORKER_2_PRIMARY".equalsIgnoreCase(nodeKey)) {
            url = urlWorker2Primary;
        } else if ("WORKER_2_STANDBY".equalsIgnoreCase(nodeKey)) {
            url = urlWorker2Standby;
        } else {
            url = urlCoordinator;
        }
        return DriverManager.getConnection(url, dbUser, dbPass);
    }

    public List<Map<String, String>> fetchTrafficLogs() {
        List<Map<String, String>> list = new ArrayList<>();
        String sql = "SELECT log_id, client_ip, server_node, command, routing_key, status, message, created_at " +
                     "FROM system_access_logs ORDER BY created_at DESC LIMIT 100";
        try (Connection conn = getConnection("COORDINATOR");
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, String> row = new LinkedHashMap<>();
                row.put("log_id", rs.getString("log_id"));
                row.put("client_ip", rs.getString("client_ip"));
                row.put("server_node", rs.getString("server_node"));
                row.put("command", rs.getString("command"));
                row.put("routing_key", rs.getString("routing_key"));
                row.put("status", rs.getString("status"));
                row.put("message", rs.getString("message"));
                row.put("created_at", String.valueOf(rs.getTimestamp("created_at")));
                list.add(row);
            }
        } catch (SQLException e) {
            String fallbackSql = "SELECT transaction_id, from_account, to_account, amount, transaction_type, status, created_at " +
                                 "FROM transactions ORDER BY created_at DESC LIMIT 50";
            try (Connection conn = getConnection("COORDINATOR");
                 PreparedStatement ps = conn.prepareStatement(fallbackSql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    row.put("log_id", rs.getString("transaction_id"));
                    row.put("client_ip", "N/A");
                    row.put("server_node", "server-distributed");
                    row.put("command", rs.getString("transaction_type"));
                    row.put("routing_key", rs.getString("from_account"));
                    row.put("status", rs.getString("status"));
                    row.put("message", "Transfer " + rs.getBigDecimal("amount") + " to " + rs.getString("to_account"));
                    row.put("created_at", String.valueOf(rs.getTimestamp("created_at")));
                    list.add(row);
                }
            } catch (SQLException ignored) {}
        }
        return list;
    }

    public QueryResult fetchTableRecords(String nodeKey, String tableName) throws SQLException {
        if (tableName == null || (!ALLOWED_TABLES.contains(tableName.toLowerCase()) && !tableName.matches("^[a-zA-Z0-9_]{1,64}$"))) {
            throw new IllegalArgumentException("Invalid table name: " + tableName);
        }

        String safeTableName = tableName.replaceAll("[^a-zA-Z0-9_]", "");
        String sql;

        if ("WORKER_1_PRIMARY".equalsIgnoreCase(nodeKey) && ALLOWED_TABLES.contains(safeTableName.toLowerCase()) && !safeTableName.toLowerCase().startsWith("system_")) {
            String col = "account_id";
            if ("transactions".equalsIgnoreCase(safeTableName)) {
                col = "from_account";
            }
            sql = "SELECT * FROM " + safeTableName + " WHERE get_shard_id_for_distribution_column('" + safeTableName + "', " + col + "::text) IN (SELECT shardid FROM pg_dist_shard_placement WHERE nodename = 'citus-worker-1') LIMIT 200";
        } else if ("WORKER_2_PRIMARY".equalsIgnoreCase(nodeKey) && ALLOWED_TABLES.contains(safeTableName.toLowerCase()) && !safeTableName.toLowerCase().startsWith("system_")) {
            String col = "account_id";
            if ("transactions".equalsIgnoreCase(safeTableName)) {
                col = "from_account";
            }
            sql = "SELECT * FROM " + safeTableName + " WHERE get_shard_id_for_distribution_column('" + safeTableName + "', " + col + "::text) IN (SELECT shardid FROM pg_dist_shard_placement WHERE nodename = 'citus-worker-2') LIMIT 200";
        } else {
            sql = "SELECT * FROM " + safeTableName + " LIMIT 200";
        }

        try (Connection conn = getConnection(nodeKey);
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {

            ResultSetMetaData meta = rs.getMetaData();
            int colCount = meta.getColumnCount();

            Vector<String> columns = new Vector<>();
            for (int i = 1; i <= colCount; i++) {
                columns.add(meta.getColumnName(i));
            }

            Vector<Vector<Object>> data = new Vector<>();
            while (rs.next()) {
                Vector<Object> row = new Vector<>();
                for (int i = 1; i <= colCount; i++) {
                    row.add(rs.getObject(i));
                }
                data.add(row);
            }
            return new QueryResult(columns, data);
        }
    }

    public List<Map<String, String>> fetchAccountsList() throws SQLException {
        List<Map<String, String>> accounts = new ArrayList<>();
        String sql = "SELECT account_id, full_name, cccd, phone, balance, status, created_at, failed_pin_attempts, pin_locked_until FROM accounts ORDER BY created_at DESC";
        try (Connection conn = getConnection("COORDINATOR");
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, String> acc = new LinkedHashMap<>();
                acc.put("account_id", rs.getString("account_id"));
                acc.put("full_name", rs.getString("full_name"));
                acc.put("cccd", rs.getString("cccd"));
                acc.put("phone", rs.getString("phone"));
                acc.put("balance", String.valueOf(rs.getBigDecimal("balance")));
                acc.put("status", rs.getString("status"));
                acc.put("created_at", String.valueOf(rs.getTimestamp("created_at")));
                acc.put("failed_pin_attempts", String.valueOf(rs.getInt("failed_pin_attempts")));
                acc.put("pin_locked_until", String.valueOf(rs.getTimestamp("pin_locked_until")));
                accounts.add(acc);
            }
        }
        return accounts;
    }

    public boolean updateAccountStatus(String accountId, String newStatus) throws SQLException {
        if (accountId == null || (!"ACTIVE".equalsIgnoreCase(newStatus) && !"LOCKED".equalsIgnoreCase(newStatus))) {
            return false;
        }
        String sql;
        if ("ACTIVE".equalsIgnoreCase(newStatus)) {
            sql = "UPDATE accounts SET status = ?, failed_pin_attempts = 0, pin_locked_until = NULL, failed_login_attempts = 0, login_locked_until = NULL WHERE account_id = ?";
        } else {
            sql = "UPDATE accounts SET status = ? WHERE account_id = ?";
        }

        try (Connection conn = getConnection("COORDINATOR");
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newStatus.toUpperCase());
            ps.setString(2, accountId);
            int rows = ps.executeUpdate();
            if (rows > 0) {
                syncStatusToStandby(accountId, newStatus.toUpperCase());
                return true;
            }
        }
        return false;
    }

    private void syncStatusToStandby(String accountId, String status) {
        String sql = "UPDATE accounts SET status = ? WHERE account_id = ?";
        for (String node : Arrays.asList("WORKER_1_STANDBY", "WORKER_2_STANDBY")) {
            try (Connection conn = getConnection(node);
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, status);
                ps.setString(2, accountId);
                ps.executeUpdate();
            } catch (SQLException ignored) {}
        }
    }

    public boolean createAccount(String accountId, String fullName, String cccd, String phone, String password, String pin, BigDecimal initialBalance) throws SQLException {
        if (accountId == null || !accountId.matches("^[0-9]{6,20}$")) {
            throw new IllegalArgumentException("So tai khoan chi chua chu so (tu 6 den 20 so)");
        }
        if (fullName == null || fullName.trim().isEmpty()) {
            throw new IllegalArgumentException("Ho va ten khong duoc de trong");
        }
        if (cccd == null || !cccd.matches("^[0-9]{9,12}$")) {
            throw new IllegalArgumentException("CCCD phai tu 9 den 12 chu so");
        }
        if (phone == null || !phone.matches("^[0-9]{10,11}$")) {
            throw new IllegalArgumentException("So dien thoai phai tu 10 den 11 chu so");
        }
        if (password == null || password.length() < 6) {
            throw new IllegalArgumentException("Mat khau phai tu 6 ky tu");
        }
        if (pin == null || !pin.matches("^[0-9]{6}$")) {
            throw new IllegalArgumentException("Ma PIN phai gom 6 chu so");
        }
        if (initialBalance == null || initialBalance.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("So du ban dau khong hop le");
        }

        String hashedPassword = BCrypt.hashpw(password, BCrypt.gensalt(12));
        String hashedPin = BCrypt.hashpw(pin, BCrypt.gensalt(12));
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());

        String sql = "INSERT INTO accounts (account_id, full_name, cccd, phone, password, pin, balance, status, created_at, failed_pin_attempts, failed_login_attempts) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, 0, 0)";

        try (Connection conn = getConnection("COORDINATOR");
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            ps.setString(2, fullName.trim());
            ps.setString(3, cccd);
            ps.setString(4, phone);
            ps.setString(5, hashedPassword);
            ps.setString(6, hashedPin);
            ps.setBigDecimal(7, initialBalance);
            ps.setTimestamp(8, now);
            int rows = ps.executeUpdate();
            if (rows > 0) {
                replicateNewAccountToStandby(accountId, fullName.trim(), cccd, phone, hashedPassword, hashedPin, initialBalance, now);
                return true;
            }
        }
        return false;
    }

    private void replicateNewAccountToStandby(String accountId, String fullName, String cccd, String phone, String hashedPassword, String hashedPin, BigDecimal balance, Timestamp createdAt) {
        String targetStandby = "WORKER_1_STANDBY";
        String checkWorkerSql = "SELECT nodename FROM pg_dist_shard_placement WHERE shardid = get_shard_id_for_distribution_column('accounts', ?::text)";
        try (Connection conn = getConnection("COORDINATOR");
             PreparedStatement ps = conn.prepareStatement(checkWorkerSql)) {
            ps.setString(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String nodename = rs.getString("nodename");
                    if (nodename != null && nodename.contains("worker-2")) {
                        targetStandby = "WORKER_2_STANDBY";
                    }
                }
            }
        } catch (SQLException ignored) {}

        String sql = "INSERT INTO accounts (account_id, full_name, cccd, phone, password, pin, balance, status, created_at) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?) ON CONFLICT (account_id) DO NOTHING";
        try (Connection conn = getConnection(targetStandby);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accountId);
            ps.setString(2, fullName);
            ps.setString(3, cccd);
            ps.setString(4, phone);
            ps.setString(5, hashedPassword);
            ps.setString(6, hashedPin);
            ps.setBigDecimal(7, balance);
            ps.setTimestamp(8, createdAt);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    public boolean isTcpPortOpen(String host, int port, int timeoutMs) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public String controlContainer(String containerName, String action) {
        if (!ALLOWED_CONTAINERS.contains(containerName)) {
            return "REJECTED: Container not allowed";
        }
        if (!"start".equalsIgnoreCase(action) && !"stop".equalsIgnoreCase(action) && !"restart".equalsIgnoreCase(action)) {
            return "REJECTED: Action not allowed";
        }

        try {
            ProcessBuilder pb = new ProcessBuilder("docker", action.toLowerCase(), containerName);
            pb.redirectErrorStream(true);
            Process process = pb.start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append("\n");
                }
            }
            int exitCode = process.waitFor();
            if (exitCode == 0) {
                return "SUCCESS: " + action.toUpperCase() + " " + containerName;
            } else {
                return "ERROR (Code " + exitCode + "): " + sb.toString().trim();
            }
        } catch (Exception e) {
            return "EXCEPTION: " + e.getMessage();
        }
    }

    public static class QueryResult {
        private final Vector<String> columns;
        private final Vector<Vector<Object>> data;

        public QueryResult(Vector<String> columns, Vector<Vector<Object>> data) {
            this.columns = columns;
            this.data = data;
        }

        public Vector<String> getColumns() {
            return columns;
        }

        public Vector<Vector<Object>> getData() {
            return data;
        }
    }
}
