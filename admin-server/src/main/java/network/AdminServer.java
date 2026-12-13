package network;

import handler.AdminCommandDispatcher;
import model.Request;
import model.Response;
import network.MessageReader;
import network.MessageWriter;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * TCP server của module admin-server (giống BankServer: accept loop + thread pool).
 *
 * Wire format: 1 dòng JSON/Request → 1 dòng JSON/Response.
 */
public class AdminServer {

    private static final int CORE_POOL_SIZE = 10;
    private static final int MAX_POOL_SIZE = 100;
    private static final int QUEUE_CAPACITY = 200;
    private static final long KEEP_ALIVE_SECONDS = 60L;

    private final String serverId;
    private final int port;
    private final AdminCommandDispatcher dispatcher;
    private final ThreadPoolExecutor threadPool;
    private volatile boolean running;

    public AdminServer(String serverId, int port) {
        this(serverId, port, new AdminCommandDispatcher());
    }

    public AdminServer(String serverId, int port, AdminCommandDispatcher dispatcher) {
        this.serverId = serverId != null ? serverId : "admin-server";
        this.port = port;
        this.dispatcher = dispatcher != null ? dispatcher : new AdminCommandDispatcher();
        this.threadPool = new ThreadPoolExecutor(
                CORE_POOL_SIZE,
                MAX_POOL_SIZE,
                KEEP_ALIVE_SECONDS,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(QUEUE_CAPACITY),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
    }

    /** Mở ServerSocket và chạy vòng lặp accept cho tới khi server bị dừng. */
    public void start() {
        running = true;
        System.out.println("[admin-server] " + serverId + " đang lắng nghe trên cổng " + port + " ...");
        try (ServerSocket serverSocket = new ServerSocket(port)) {
            System.out.println("[admin-server] " + serverId + " đã sẵn sàng nhận kết nối quản trị.");
            while (running && !serverSocket.isClosed()) {
                try {
                    Socket socket = serverSocket.accept();
                    threadPool.submit(() -> handleClient(socket));
                } catch (IOException e) {
                    if (running) {
                        System.err.println("[admin-server] Lỗi chấp nhận kết nối: " + e.getMessage());
                    }
                }
            }
        } catch (IOException e) {
            System.err.println("[admin-server] Không mở được cổng " + port + " cho admin server: " + e.getMessage());
        } finally {
            stop();
        }
    }

    /** Dừng server (chủ yếu dùng cho shutdown hook / test). */
    public void stop() {
        running = false;
        threadPool.shutdownNow();
    }

    public int getPort() {
        return port;
    }

    public String getServerId() {
        return serverId;
    }

    private void handleClient(Socket socket) {
        String clientAddr = socket.getRemoteSocketAddress() != null
                ? socket.getRemoteSocketAddress().toString() : "unknown";
        try (socket;
             MessageReader reader = new MessageReader(socket.getInputStream());
             MessageWriter writer = new MessageWriter(socket.getOutputStream())) {

            while (!socket.isClosed()) {
                Request request = reader.readRequest();
                if (request == null) {
                    break;
                }

                String commandName = request.getCommand() != null ? request.getCommand().name() : "UNKNOWN";
                System.out.println("[admin-server] " + clientAddr + " -> " + commandName
                        + " (Key: " + request.getRoutingKey() + ")");

                Response response = dispatcher.dispatch(request, clientAddr, serverId);
                writer.writeResponse(response);
            }
        } catch (IOException e) {
            System.err.println("[admin-server] Đóng kết nối quản trị " + clientAddr + ": " + e.getMessage());
        }
    }
}
