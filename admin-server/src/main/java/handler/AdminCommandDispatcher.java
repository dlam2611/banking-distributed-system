package handler;

import model.Request;
import model.Response;
import protocol.Command;
import protocol.Status;
import repository.AdminAccountRepository;
import repository.AdminAuditRepository;
import repository.AdminTransactionRepository;
import service.AdminAccessLogService;
import service.AdminAccountService;
import service.AdminAuthService;
import service.AdminClusterService;
import service.AdminDashboardService;
import service.AdminSession;
import service.AdminSessionManager;
import service.AdminSyncService;
import service.AdminTransactionService;
import service.AdminUserService;
import service.ServiceResult;

import java.sql.SQLException;
import java.util.EnumSet;
import java.util.Set;

/**
 * Bộ điều phối lệnh admin (contract §7.2).
 *
 * Trách nhiệm:
 *  - Validate token (trừ ADMIN_LOGIN) qua {@link AdminSessionManager}.
 *  - Phân quyền theo bảng §4.1: các lệnh GHI yêu cầu role ADMIN, còn lại mọi role đã đăng nhập.
 *  - Switch 25 lệnh ADMIN_* (+ PING) sang handler tương ứng.
 *  - Map ServiceResult → Response, bắt SQLException → INTERNAL_ERROR, IllegalArgumentException → INVALID_INPUT.
 *  - Luôn gắn serverNodeId.
 */
public class AdminCommandDispatcher {

    /** Các lệnh bắt buộc role ADMIN (bảng §4.1 - cột "Quyền" = ADMIN). */
    private static final Set<Command> ADMIN_ONLY_COMMANDS = EnumSet.of(
            Command.ADMIN_USER_CREATE,
            Command.ADMIN_USER_STATUS,
            Command.ADMIN_ACCOUNT_CREATE,
            Command.ADMIN_ACCOUNT_UPDATE,
            Command.ADMIN_ACCOUNT_STATUS,
            Command.ADMIN_ACCOUNT_RESET_PIN,
            Command.ADMIN_ACCOUNT_RESET_LOGIN,
            Command.ADMIN_ACCOUNT_ADJUST_BALANCE,
            Command.ADMIN_CONTAINER_ACTION,
            Command.ADMIN_SYNC_RECONCILE
    );

    private final AdminAuthHandler authHandler;
    private final AdminAccountHandler accountHandler;
    private final AdminTransactionHandler transactionHandler;
    private final AdminAccessLogHandler accessLogHandler;
    private final AdminClusterHandler clusterHandler;
    private final AdminDashboardHandler dashboardHandler;
    private final AdminUserHandler userHandler;
    private final AdminSyncHandler syncHandler;
    private final AdminSyncService syncService;

    public AdminCommandDispatcher() {
        this.syncService = new AdminSyncService();
        AdminAuthService authService = new AdminAuthService();
        AdminAccountService accountService = new AdminAccountService(
                new AdminAccountRepository(), new AdminTransactionRepository(), new AdminAuditRepository(), syncService);
        AdminTransactionService transactionService = new AdminTransactionService();
        AdminAccessLogService accessLogService = new AdminAccessLogService();
        AdminClusterService clusterService = new AdminClusterService();
        AdminDashboardService dashboardService = new AdminDashboardService();
        AdminUserService userService = new AdminUserService();

        this.authHandler = new AdminAuthHandler(authService);
        this.accountHandler = new AdminAccountHandler(accountService);
        this.transactionHandler = new AdminTransactionHandler(transactionService);
        this.accessLogHandler = new AdminAccessLogHandler(accessLogService);
        this.clusterHandler = new AdminClusterHandler(clusterService);
        this.dashboardHandler = new AdminDashboardHandler(dashboardService);
        this.userHandler = new AdminUserHandler(userService);
        this.syncHandler = new AdminSyncHandler(syncService);
    }

    public Response dispatch(Request request, String clientAddr, String serverId) {
        if (request == null) {
            return withNodeId(Response.error(null, Status.INVALID_INPUT, "Request không hợp lệ!"), serverId);
        }

        Command command = request.getCommand();
        if (command == null) {
            return withNodeId(Response.error(request.getRequestId(), Status.INVALID_INPUT,
                    "Thiếu trường command trong request!"), serverId);
        }

        Response response;
        try {
            if (command == Command.PING) {
                return withNodeId(Response.success(request.getRequestId(), "PONG", null), serverId);
            }

            // 1) Validate token cho mọi lệnh trừ ADMIN_LOGIN
            AdminSession session = null;
            if (command != Command.ADMIN_LOGIN) {
                session = AdminSessionManager.getInstance().validate(request.getToken());
                if (session == null) {
                    return withNodeId(Response.error(request.getRequestId(), Status.UNAUTHORIZED,
                            "Phiên đăng nhập quản trị không hợp lệ hoặc đã hết hạn, vui lòng đăng nhập lại!"), serverId);
                }
                // 2) Phân quyền theo bảng §4.1
                if (ADMIN_ONLY_COMMANDS.contains(command) && !session.isAdmin()) {
                    return withNodeId(Response.error(request.getRequestId(), Status.FORBIDDEN,
                            "Bạn không có quyền thực hiện thao tác này (yêu cầu vai trò ADMIN)!"), serverId);
                }
            }

            // 3) Điều phối tới handler tương ứng
            ServiceResult result = switch (command) {
                case ADMIN_LOGIN -> authHandler.login(request, clientAddr);
                case ADMIN_LOGOUT -> authHandler.logout(request);
                case ADMIN_PROFILE -> authHandler.profile(session);
                case ADMIN_CHANGE_PASSWORD -> authHandler.changePassword(request, session, clientAddr);

                case ADMIN_USER_LIST -> userHandler.list();
                case ADMIN_USER_CREATE -> userHandler.create(request, session, clientAddr);
                case ADMIN_USER_STATUS -> userHandler.setStatus(request, session, clientAddr);

                case ADMIN_ACCOUNT_LIST -> accountHandler.list(request);
                case ADMIN_ACCOUNT_GET -> accountHandler.get(request);
                case ADMIN_ACCOUNT_CREATE -> accountHandler.create(request, session, clientAddr);
                case ADMIN_ACCOUNT_UPDATE -> accountHandler.update(request, session, clientAddr);
                case ADMIN_ACCOUNT_STATUS -> accountHandler.setStatus(request, session, clientAddr);
                case ADMIN_ACCOUNT_RESET_PIN -> accountHandler.resetPin(request, session, clientAddr);
                case ADMIN_ACCOUNT_RESET_LOGIN -> accountHandler.resetLogin(request, session, clientAddr);
                case ADMIN_ACCOUNT_ADJUST_BALANCE -> accountHandler.adjustBalance(request, session, clientAddr);

                case ADMIN_TX_LIST -> transactionHandler.list(request);
                case ADMIN_TX_GET -> transactionHandler.get(request);
                case ADMIN_TX_SUMMARY -> transactionHandler.summary(request);

                case ADMIN_ACCESS_LOG_LIST -> accessLogHandler.accessLogs(request);
                case ADMIN_AUDIT_LOG_LIST -> accessLogHandler.auditLogs(request);

                case ADMIN_CLUSTER_STATUS -> clusterHandler.status();
                case ADMIN_CONTAINER_ACTION -> clusterHandler.containerAction(request, session, clientAddr);
                case ADMIN_TABLE_RECORDS -> clusterHandler.tableRecords(request);

                case ADMIN_DASHBOARD_STATS -> dashboardHandler.stats();
                case ADMIN_SYNC_RECONCILE -> syncHandler.reconcile(session, clientAddr);

                default -> null;
            };

            if (result == null) {
                response = Response.error(request.getRequestId(), Status.INVALID_INPUT,
                        "Lệnh không được hỗ trợ trên admin server: " + command);
            } else {
                response = toResponse(request, result);
            }
        } catch (IllegalArgumentException e) {
            response = Response.error(request.getRequestId(), Status.INVALID_INPUT,
                    e.getMessage() != null ? e.getMessage() : "Dữ liệu đầu vào không hợp lệ!");
        } catch (Exception e) {
            // Handler/service tự bắt SQLException; vẫn map tường minh nếu có lọt ra ngoài
            if (e instanceof SQLException) {
                System.err.println("[" + serverId + "] Lỗi SQL khi xử lý lệnh " + command + ": " + e.getMessage());
                response = Response.error(request.getRequestId(), Status.INTERNAL_ERROR,
                        "Lỗi cơ sở dữ liệu khi xử lý lệnh " + command + ": " + e.getMessage());
            } else {
                System.err.println("[" + serverId + "] Lỗi không xác định khi xử lý lệnh " + command + ": " + e.getMessage());
                response = Response.error(request.getRequestId(), Status.INTERNAL_ERROR,
                        "Lỗi máy chủ khi xử lý lệnh " + command + ": " + e.getMessage());
            }
        }

        return withNodeId(response, serverId);
    }

    /** Số lệnh ADMIN_* được hỗ trợ (dùng cho log khởi động). */
    public int getSupportedCommandCount() {
        int count = 0;
        for (Command command : Command.values()) {
            if (command.name().startsWith("ADMIN_")) {
                count++;
            }
        }
        return count;
    }

    private Response toResponse(Request request, ServiceResult result) {
        if (result.isSuccess()) {
            Response response = Response.success(request.getRequestId(), result.getMessage(), result.getData());
            if (result.getToken() != null) {
                response.setToken(result.getToken());
            }
            return response;
        }
        Status status = result.getStatus() != null ? result.getStatus() : Status.FAILED;
        return Response.error(request.getRequestId(), status, result.getMessage());
    }

    private Response withNodeId(Response response, String serverId) {
        if (response != null) {
            response.setServerNodeId(serverId);
        }
        return response;
    }
}
