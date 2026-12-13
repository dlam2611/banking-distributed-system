package client;

import dto.admin.AdminAccessLogQueryDTO;
import dto.admin.AdminAccountQueryDTO;
import dto.admin.AdminAccountStatusDTO;
import dto.admin.AdminAdjustBalanceDTO;
import dto.admin.AdminChangePasswordDTO;
import dto.admin.AdminContainerActionDTO;
import dto.admin.AdminCreateAccountDTO;
import dto.admin.AdminCreateUserDTO;
import dto.admin.AdminLoginDTO;
import dto.admin.AdminResetPinDTO;
import dto.admin.AdminTableQueryDTO;
import dto.admin.AdminTransactionKeyDTO;
import dto.admin.AdminTransactionQueryDTO;
import dto.admin.AdminUpdateAccountDTO;
import dto.admin.AdminUserStatusDTO;
import model.Account;
import model.AdminUser;
import model.Request;
import model.Response;
import network.MessageReader;
import network.MessageWriter;
import protocol.Command;
import protocol.Status;
import util.JsonUtil;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Client TCP cho admin console, kết nối tới module admin-server.
 *
 * <p>Đặc điểm:
 * <ul>
 *   <li>Giữ 1 socket persistent (keep-alive) giống {@code client/network/SocketClient} của khách hàng,
 *       tránh bắt tay TCP lặp lại và cạn kiệt cổng TIME_WAIT.</li>
 *   <li>Tự động gắn admin session token vào mọi {@link Request} nếu request chưa có token.</li>
 *   <li>Cung cấp 1 phương thức cho mỗi command {@code ADMIN_*} theo contract §4.1.</li>
 *   <li>Không truy cập DB trực tiếp — mọi thao tác đi qua admin server.</li>
 * </ul>
 *
 * <p>Cấu hình: đọc {@code admin-client.properties} (khóa {@code admin.host} / {@code admin.port} /
 * {@code admin.timeout.ms}) nếu có trong classpath; sau đó biến môi trường {@code ADMIN_HOST} /
 * {@code ADMIN_PORT} được ưu tiên hơn; mặc định {@code 127.0.0.1:8082}.
 */
public class AdminClient {

    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 8082;
    public static final int DEFAULT_TIMEOUT_MS = 10000;

    private static final String CONFIG_RESOURCE = "admin-client.properties";

    private String host;
    private int port;
    private int timeoutMs;
    private String token;

    private Socket socket;
    private MessageWriter writer;
    private MessageReader reader;
    private final Object socketLock = new Object();

    public AdminClient() {
        loadConfig();
    }

    public AdminClient(String host, int port) {
        loadConfig();
        this.host = host;
        this.port = port;
    }

    private void loadConfig() {
        this.host = DEFAULT_HOST;
        this.port = DEFAULT_PORT;
        this.timeoutMs = DEFAULT_TIMEOUT_MS;

        try (InputStream in = AdminClient.class.getClassLoader().getResourceAsStream(CONFIG_RESOURCE)) {
            if (in != null) {
                Properties props = new Properties();
                props.load(in);
                String cfgHost = props.getProperty("admin.host");
                if (cfgHost != null && !cfgHost.trim().isEmpty()) {
                    this.host = cfgHost.trim();
                }
                this.port = parseInt(props.getProperty("admin.port"), this.port);
                this.timeoutMs = parseInt(props.getProperty("admin.timeout.ms"), this.timeoutMs);
            }
        } catch (Exception ignored) {
            // Thiếu file cấu hình không phải lỗi: dùng default.
        }

        // Biến môi trường ưu tiên cao nhất (dùng khi chạy nhiều môi trường khác nhau).
        String envHost = System.getenv("ADMIN_HOST");
        String envPort = System.getenv("ADMIN_PORT");
        if (envHost != null && !envHost.trim().isEmpty()) {
            this.host = envHost.trim();
        }
        if (envPort != null && !envPort.trim().isEmpty()) {
            this.port = parseInt(envPort, this.port);
        }
    }

    private static int parseInt(String value, int defaultValue) {
        if (value == null || value.trim().isEmpty()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    // ==================== Giao vận ====================

    /**
     * Gửi request tới admin server và trả Response. Không ném exception ra ngoài:
     * lỗi mạng được đóng gói thành {@link Status#SERVER_UNAVAILABLE}.
     */
    public Response send(Request request) {
        if (request == null) {
            return Response.error(null, Status.INVALID_REQUEST, "Yêu cầu không được để trống!");
        }

        // Tự động gắn admin session token vào request.
        if (request.getToken() == null && this.token != null) {
            request.setToken(this.token);
        }

        try {
            return execute(request);
        } catch (IOException e) {
            closeConnection();
            return Response.error(
                    request.getRequestId(),
                    Status.SERVER_UNAVAILABLE,
                    "Không thể kết nối tới admin server tại " + host + ":" + port + " (" + e.getMessage() + ")"
            );
        }
    }

    private Response execute(Request request) throws IOException {
        synchronized (socketLock) {
            try {
                ensureConnected();
                writer.writeRequest(request);
                Response response = reader.readResponse();
                if (response == null) {
                    closeConnection();
                    throw new IOException("Admin server đã đóng kết nối, không nhận được phản hồi!");
                }
                return response;
            } catch (IOException e) {
                closeConnection();
                throw e;
            }
        }
    }

    private void ensureConnected() throws IOException {
        if (socket == null || socket.isClosed() || !socket.isConnected()) {
            socket = new Socket();
            socket.setReuseAddress(true);
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            writer = new MessageWriter(socket.getOutputStream());
            reader = new MessageReader(socket.getInputStream());
        }
    }

    public void closeConnection() {
        synchronized (socketLock) {
            try {
                if (writer != null) {
                    writer.close();
                }
                if (reader != null) {
                    reader.close();
                }
                if (socket != null && !socket.isClosed()) {
                    socket.close();
                }
            } catch (Exception ignored) {
            }
            socket = null;
            writer = null;
            reader = null;
        }
    }

    // ==================== Xác thực ====================

    /**
     * Đăng nhập admin. Nếu thành công thì lưu token để tự gắn cho các lệnh sau.
     */
    public Response login(String username, String password) {
        AdminLoginDTO dto = new AdminLoginDTO(username, password);
        Response response = send(new Request(Command.ADMIN_LOGIN, null, JsonUtil.toJson(dto)));
        if (isSuccess(response) && response.getToken() != null && !response.getToken().trim().isEmpty()) {
            this.token = response.getToken().trim();
        }
        return response;
    }

    public Response logout() {
        Response response = send(new Request(Command.ADMIN_LOGOUT, "ADMIN", null));
        this.token = null;
        closeConnection();
        return response;
    }

    public Response profile() {
        return send(new Request(Command.ADMIN_PROFILE, null, null));
    }

    public Response changePassword(String oldPassword, String newPassword) {
        AdminChangePasswordDTO dto = new AdminChangePasswordDTO(oldPassword, newPassword);
        return send(new Request(Command.ADMIN_CHANGE_PASSWORD, null, JsonUtil.toJson(dto)));
    }

    // ==================== Quản trị viên (admin users) ====================

    public Response adminUserList() {
        return send(new Request(Command.ADMIN_USER_LIST, null, null));
    }

    public Response adminUserCreate(AdminCreateUserDTO dto) {
        return send(new Request(Command.ADMIN_USER_CREATE, null, JsonUtil.toJson(dto)));
    }

    public Response adminUserStatus(String adminId, String status) {
        AdminUserStatusDTO dto = new AdminUserStatusDTO(adminId, status);
        return send(new Request(Command.ADMIN_USER_STATUS, null, JsonUtil.toJson(dto)));
    }

    // ==================== Tài khoản khách hàng ====================

    public Response accountList(AdminAccountQueryDTO dto) {
        return send(new Request(Command.ADMIN_ACCOUNT_LIST, null, JsonUtil.toJson(dto)));
    }

    public Response accountGet(String accountId) {
        Request request = new Request(Command.ADMIN_ACCOUNT_GET, accountId, null);
        return send(request);
    }

    public Response accountCreate(AdminCreateAccountDTO dto) {
        return send(new Request(Command.ADMIN_ACCOUNT_CREATE, dto.getAccountId(), JsonUtil.toJson(dto)));
    }

    public Response accountUpdate(AdminUpdateAccountDTO dto) {
        return send(new Request(Command.ADMIN_ACCOUNT_UPDATE, dto.getAccountId(), JsonUtil.toJson(dto)));
    }

    public Response accountStatus(AdminAccountStatusDTO dto) {
        return send(new Request(Command.ADMIN_ACCOUNT_STATUS, dto.getAccountId(), JsonUtil.toJson(dto)));
    }

    public Response accountResetPin(AdminResetPinDTO dto) {
        return send(new Request(Command.ADMIN_ACCOUNT_RESET_PIN, dto.getAccountId(), JsonUtil.toJson(dto)));
    }

    public Response accountResetLogin(String accountId) {
        return send(new Request(Command.ADMIN_ACCOUNT_RESET_LOGIN, accountId, null));
    }

    public Response accountAdjustBalance(AdminAdjustBalanceDTO dto) {
        return send(new Request(Command.ADMIN_ACCOUNT_ADJUST_BALANCE, dto.getAccountId(), JsonUtil.toJson(dto)));
    }

    // ==================== Giao dịch ====================

    public Response transactionList(AdminTransactionQueryDTO dto) {
        return send(new Request(Command.ADMIN_TX_LIST, dto.getAccountId(), JsonUtil.toJson(dto)));
    }

    public Response transactionGet(AdminTransactionKeyDTO dto) {
        return send(new Request(Command.ADMIN_TX_GET, dto.getFromAccount(), JsonUtil.toJson(dto)));
    }

    public Response transactionSummary(AdminTransactionQueryDTO dto) {
        return send(new Request(Command.ADMIN_TX_SUMMARY, dto.getAccountId(), JsonUtil.toJson(dto)));
    }

    // ==================== Nhật ký ====================

    public Response accessLogList(AdminAccessLogQueryDTO dto) {
        return send(new Request(Command.ADMIN_ACCESS_LOG_LIST, null, JsonUtil.toJson(dto)));
    }

    public Response auditLogList(AdminAccessLogQueryDTO dto) {
        return send(new Request(Command.ADMIN_AUDIT_LOG_LIST, null, JsonUtil.toJson(dto)));
    }

    // ==================== Cluster / container / inspector ====================

    public Response clusterStatus() {
        return send(new Request(Command.ADMIN_CLUSTER_STATUS, null, null));
    }

    public Response containerAction(AdminContainerActionDTO dto) {
        return send(new Request(Command.ADMIN_CONTAINER_ACTION, null, JsonUtil.toJson(dto)));
    }

    public Response tableRecords(AdminTableQueryDTO dto) {
        return send(new Request(Command.ADMIN_TABLE_RECORDS, null, JsonUtil.toJson(dto)));
    }

    public Response dashboardStats() {
        return send(new Request(Command.ADMIN_DASHBOARD_STATS, null, null));
    }

    public Response syncReconcile() {
        return send(new Request(Command.ADMIN_SYNC_RECONCILE, null, null));
    }

    // ==================== Tiện ích parse Response.data ====================

    public static boolean isSuccess(Response response) {
        return response != null && response.getStatus() == Status.SUCCESS;
    }

    /**
     * Parse {@code Response.data} là mảng JSON các object phẳng thành List&lt;Map&gt;.
     * Dùng được cho account list, transaction list, log list, cluster status, sync result,
     * dashboard stats, tx summary...
     */
    public static List<Map<String, String>> parseMapList(String data) {
        List<Map<String, String>> list = new ArrayList<>();
        if (data == null || data.trim().isEmpty()) {
            return list;
        }
        for (String item : JsonUtil.parseJsonArray(data)) {
            String trimmed = item.trim();
            if (trimmed.startsWith("{")) {
                list.add(JsonUtil.parseJsonToMap(trimmed));
            }
        }
        return list;
    }

    /**
     * Parse {@code Response.data} là 1 object JSON phẳng (ví dụ ADMIN_ACCOUNT_GET, profile).
     */
    public static Map<String, String> parseMap(String data) {
        if (data == null || data.trim().isEmpty()) {
            return new java.util.LinkedHashMap<>();
        }
        String trimmed = data.trim();
        if (!trimmed.startsWith("{")) {
            return new java.util.LinkedHashMap<>();
        }
        return JsonUtil.parseJsonToMap(trimmed);
    }

    /**
     * Parse danh sách tài khoản qua {@code JsonUtil.fromJson(..., Account.class)}.
     * (UI dùng {@link #parseMapList(String)} để có đủ failed_* attempts / locked_until.)
     */
    public static List<Account> parseAccountList(String data) {
        List<Account> accounts = new ArrayList<>();
        if (data == null || data.trim().isEmpty()) {
            return accounts;
        }
        for (String item : JsonUtil.parseJsonArray(data)) {
            try {
                Account account = JsonUtil.fromJson(item, Account.class);
                if (account != null) {
                    accounts.add(account);
                }
            } catch (Exception ignored) {
            }
        }
        return accounts;
    }

    public static Account parseAccount(String data) {
        if (data == null || data.trim().isEmpty()) {
            return null;
        }
        try {
            return JsonUtil.fromJson(data.trim(), Account.class);
        } catch (Exception e) {
            return null;
        }
    }

    public static AdminUser parseAdminUser(String data) {
        if (data == null || data.trim().isEmpty()) {
            return null;
        }
        try {
            return JsonUtil.fromJson(data.trim(), AdminUser.class);
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== Getter / setter ====================

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public boolean hasToken() {
        return token != null && !token.trim().isEmpty();
    }

    public String getEndpoint() {
        return host + ":" + port;
    }
}
