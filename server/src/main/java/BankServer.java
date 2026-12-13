import handler.CheckAccountHandler;
import handler.DepositHandler;
import handler.LoginHandler;
import handler.RegisterHandler;
import handler.TransferHandler;
import handler.WithdrawHandler;
import model.Request;
import model.Response;
import model.Transaction;
import network.MessageReader;
import network.MessageWriter;
import protocol.Command;
import protocol.Status;
import repository.DBConnection;
import repository.TransactionRepository;
import service.AccountService;
import service.TransferService;
import util.JsonUtil;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.LinkedBlockingQueue;

public class BankServer {

    private static final AccountService accountService = new AccountService();
    private static final TransferService transferService = new TransferService();
    private static final service.CashService cashService = new service.CashService();
    private static final TransactionRepository transactionRepository = new TransactionRepository();

    private static final RegisterHandler registerHandler = new RegisterHandler(accountService);
    private static final LoginHandler loginHandler = new LoginHandler(accountService);
    private static final TransferHandler transferHandler = new TransferHandler(transferService);
    private static final CheckAccountHandler checkAccountHandler = new CheckAccountHandler(accountService);
    private static final DepositHandler depositHandler = new DepositHandler(cashService);
    private static final WithdrawHandler withdrawHandler = new WithdrawHandler(cashService);

    private static final ThreadPoolExecutor threadPool = new ThreadPoolExecutor(
            10,
            150,
            60L,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(500),
            new ThreadPoolExecutor.CallerRunsPolicy()
    );

    public static void main(String[] args) {
        String serverId = args.length > 0 ? args[0] : "server-1";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 8080;

        // Khởi động tiến trình tự động đối soát và giải phóng giao dịch treo (Lỗi 19)
        service.ReconciliationService reconciliationService = new service.ReconciliationService();
        reconciliationService.start();

        // Khởi động bộ dò primary + failover sang standby (tự động chuyển vùng dữ liệu khi primary chết)
        repository.FailoverManager.getInstance().start();

        // Daemon hoàn tất / hoàn tiền các giao dịch chuyển tiền liên cụm bị treo
        service.PendingTransferRecoveryDaemon pendingTransferDaemon = new service.PendingTransferRecoveryDaemon();
        pendingTransferDaemon.start();

        // Dọn session hết hạn + idempotency keys cũ (tránh phình dữ liệu theo thời gian)
        service.SessionManager.getInstance().cleanupExpired();
        try {
            int removedKeys = new TransactionRepository().deleteOldIdempotencyKeys(7);
            if (removedKeys > 0) {
                System.out.println("[Maintenance] Đã dọn " + removedKeys + " idempotency key cũ (> 7 ngày).");
            }
        } catch (Exception ignored) {
        }

        // Khởi động tiến trình tự động re-sync bù khi Primary Node hồi phục cho từng cụm Worker
        repository.SyncRecoveryManager recoveryManager1 = new repository.SyncRecoveryManager(
                repository.SyncReplicationRepository.getInstance().getWorker1Cluster()
        );
        recoveryManager1.startAutoRecoveryDaemon();

        repository.SyncRecoveryManager recoveryManager2 = new repository.SyncRecoveryManager(
                repository.SyncReplicationRepository.getInstance().getWorker2Cluster()
        );
        recoveryManager2.startAutoRecoveryDaemon();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            recoveryManager1.stop();
            recoveryManager2.stop();
            reconciliationService.stop();
            repository.FailoverManager.getInstance().stop();
            pendingTransferDaemon.stop();
            repository.DBConnection.shutdown();
        }));

        try (ServerSocket serverSocket = new ServerSocket(port)) {
            System.out.println("Bank Server [" + serverId + "] listening on port " + port);

            while (!serverSocket.isClosed()) {
                Socket socket = serverSocket.accept();
                threadPool.submit(() -> handleClient(socket, serverId));
            }
        } catch (IOException e) {
            System.err.println("Server [" + serverId + "] error: " + e.getMessage());
        }
    }

    private static void handleClient(Socket socket, String serverId) {
        String clientAddr = socket.getRemoteSocketAddress().toString();
        try (socket;
             MessageReader reader = new MessageReader(socket.getInputStream());
             MessageWriter writer = new MessageWriter(socket.getOutputStream())) {

            while (!socket.isClosed()) {
                Request request = reader.readRequest();
                if (request == null) break;

                System.out.println("[" + serverId + "] " + clientAddr + " -> " + request.getCommand() + " (Key: " + request.getRoutingKey() + ")");

                Response response;

                if (request.getCommand() == null) {
                    response = Response.error(request.getRequestId(), Status.INVALID_INPUT, "Thiếu trường command trong request!");
                    response.setServerNodeId(serverId);
                    writer.writeResponse(response);
                    continue;
                }

                switch (request.getCommand()) {
                    case REGISTER:
                        response = registerHandler.handle(request, serverId);
                        break;

                    case LOGIN:
                        response = loginHandler.handle(request, serverId);
                        break;

                    case TRANSFER:
                        response = transferHandler.handle(request, serverId);
                        break;

                    case DEPOSIT:
                        response = depositHandler.handle(request, serverId);
                        break;

                    case WITHDRAW:
                        response = withdrawHandler.handle(request, serverId);
                        break;

                    case CHECK_ACCOUNT:
                        response = checkAccountHandler.handle(request, serverId);
                        break;

                    case GET_TRANSACTIONS:
                        String targetAcc = request.getAccountId();
                        int txLimit = 5;
                        String rawPayload = request.getPayload();
                        if (rawPayload != null && rawPayload.trim().startsWith("{")) {
                            String accInPayload = util.JsonUtil.getStringField(rawPayload, "accountId");
                            if (accInPayload != null && !accInPayload.trim().isEmpty()) {
                                targetAcc = accInPayload;
                            }
                            Integer limitInPayload = util.JsonUtil.getIntField(rawPayload, "limit");
                            if (limitInPayload != null) {
                                txLimit = Math.max(1, Math.min(limitInPayload, 200));
                            }
                        }
                        if (targetAcc == null || targetAcc.trim().isEmpty()) {
                            targetAcc = rawPayload;
                        }

                        // Kiểm tra quyền sở hữu chống lỗ hổng IDOR (Lỗi 9)
                        if (!service.SessionManager.getInstance().validateSession(request.getToken(), targetAcc != null ? targetAcc.trim() : "")) {
                            response = Response.error(request.getRequestId(), Status.UNAUTHORIZED, "Bạn không có quyền truy cập lịch sử tài khoản này!");
                            response.setServerNodeId(serverId);
                            break;
                        }

                        List<Transaction> txList = transactionRepository.findRecentByAccount(targetAcc, txLimit);
                        // Sử dụng JsonUtil chuẩn thay vì ghép chuỗi thủ công (Lỗi 3)
                        String txJson = JsonUtil.toTransactionListJson(txList);
                        response = Response.success(request.getRequestId(), "Thành công", txJson);
                        response.setServerNodeId(serverId);
                        break;

                    case PING:
                        response = Response.success(request.getRequestId(), "PONG", null);
                        response.setServerNodeId(serverId);
                        break;

                    case LOGOUT:
                        service.SessionManager.getInstance().invalidate(request.getToken());
                        response = Response.success(request.getRequestId(), "Đăng xuất thành công!", null);
                        response.setServerNodeId(serverId);
                        writer.writeResponse(response);
                        return;

                    default:
                        response = Response.error(request.getRequestId(), Status.INVALID_INPUT, "Lệnh không được hỗ trợ: " + request.getCommand());
                        response.setServerNodeId(serverId);
                        break;
                }

                logAccess(clientAddr, serverId, request, response);
                writer.writeResponse(response);
            }
        } catch (IOException e) {
            System.err.println("[" + serverId + "] Đóng kết nối client " + clientAddr + ": " + e.getMessage());
        }
    }

    private static void logAccess(String clientAddr, String serverId, Request request, Response response) {
        threadPool.submit(() -> {
            String sql = "INSERT INTO system_access_logs (log_id, client_ip, server_node, command, routing_key, status, message, created_at) " +
                         "VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
            try (Connection conn = DBConnection.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, UUID.randomUUID().toString());
                ps.setString(2, clientAddr);
                ps.setString(3, serverId);
                ps.setString(4, request.getCommand() != null ? request.getCommand().name() : "UNKNOWN");
                ps.setString(5, request.getRoutingKey() != null ? request.getRoutingKey() : "");
                ps.setString(6, response.getStatus() != null ? response.getStatus().name() : "");
                ps.setString(7, response.getMessage() != null ? response.getMessage() : "");
                ps.setTimestamp(8, Timestamp.valueOf(LocalDateTime.now()));
                ps.executeUpdate();
            } catch (Exception ignored) {}
        });
    }
}
