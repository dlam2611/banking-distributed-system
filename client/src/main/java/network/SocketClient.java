package network;

import dto.CashDTO;
import dto.LoginDTO;
import dto.RegisterDTO;
import dto.TransferDTO;
import model.Request;
import model.Response;
import model.Transaction;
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

public class SocketClient {

    private String host;
    private int primaryPort;
    private int timeoutMs;
    private String sessionToken;

    // Persistent Socket connection (Lỗi 8)
    private Socket persistentSocket;
    private MessageWriter persistentWriter;
    private MessageReader persistentReader;
    private final Object socketLock = new Object();

    private static SocketClient instance;

    public SocketClient() {
        loadConfig();
    }

    public SocketClient(String host, int port) {
        loadConfig();
        this.host = host;
        this.primaryPort = port;
    }

    private void loadConfig() {
        this.host = "127.0.0.1";
        this.primaryPort = 9000;
        this.timeoutMs = 5000;

        try (InputStream in = getClass().getClassLoader().getResourceAsStream("client.properties")) {
            if (in != null) {
                java.util.Properties props = new java.util.Properties();
                props.load(in);
                this.host = props.getProperty("lb.host", this.host).trim();
                this.primaryPort = Integer.parseInt(props.getProperty("lb.port", String.valueOf(this.primaryPort)).trim());
                this.timeoutMs = Integer.parseInt(props.getProperty("timeout.ms", String.valueOf(this.timeoutMs)).trim());
            } else {
                System.err.println("[SocketClient] WARNING: client.properties not found! Using defaults.");
            }
        } catch (Exception e) {
            System.err.println("[SocketClient] Failed to load client.properties: " + e.getMessage());
        }
    }

    public static synchronized SocketClient getInstance() {
        if (instance == null) {
            instance = new SocketClient();
        }
        return instance;
    }

    public Response send(Request request) {
        if (request == null) {
            return Response.error(null, Status.INVALID_REQUEST, "Yêu cầu không được để trống!");
        }

        // Tự động gắn Session Token vào request (Lỗi 13)
        if (request.getToken() == null && this.sessionToken != null) {
            request.setToken(this.sessionToken);
        }

        try {
            return executeSocketCall(host, primaryPort, request);
        } catch (IOException e) {
            System.err.println("Không thể kết nối Load Balancer tại " + host + ":" + primaryPort + ": " + e.getMessage());
            return Response.error(
                    request.getRequestId(),
                    Status.SERVER_UNAVAILABLE,
                    "Không thể kết nối đến máy chủ ngân hàng! Vui lòng kiểm tra lại dịch vụ."
            );
        }
    }

    public Response login(String cccd, String password) {
        LoginDTO dto = new LoginDTO(cccd, password);
        String payloadJson = JsonUtil.toJson(dto);

        Request request = new Request(Command.LOGIN, cccd);
        request.setAccountId(cccd);
        request.setPayload(payloadJson);

        Response res = send(request);
        if (res != null && res.getStatus() == Status.SUCCESS) {
            if (res.getToken() != null && !res.getToken().trim().isEmpty()) {
                this.sessionToken = res.getToken().trim();
            }
        }
        return res;
    }

    public Response register(RegisterDTO dto) {
        String payloadJson = JsonUtil.toJson(dto);

        Request request = new Request(Command.REGISTER, dto.getCccd());
        request.setAccountId(dto.getAccountId());
        request.setPayload(payloadJson);

        return send(request);
    }

    public Response checkAccount(String targetAccount) {
        if (targetAccount == null || targetAccount.trim().isEmpty()) {
            return Response.error(null, Status.INVALID_INPUT, "Số tài khoản không được để trống!");
        }
        String cleanAcc = targetAccount.trim();
        Request request = new Request(Command.CHECK_ACCOUNT, cleanAcc);
        request.setAccountId(cleanAcc);
        request.setPayload(cleanAcc);
        return send(request);
    }

    public Response transfer(String fromAccount, TransferDTO dto) {
        if (fromAccount == null || dto == null) {
            return Response.error(null, Status.INVALID_INPUT, "Thông tin chuyển tiền không hợp lệ!");
        }
        String payloadJson = JsonUtil.toJson(dto);
        Request request = new Request(Command.TRANSFER, fromAccount);
        request.setAccountId(fromAccount);
        request.setPayload(payloadJson);
        return send(request);
    }

    /**
     * Nạp tiền vào tài khoản của chính người dùng (yêu cầu session token + mã PIN).
     */
    public Response deposit(String accountId, CashDTO dto) {
        if (accountId == null || accountId.trim().isEmpty() || dto == null) {
            return Response.error(null, Status.INVALID_INPUT, "Thông tin nạp tiền không hợp lệ!");
        }
        String cleanAcc = accountId.trim();
        String payloadJson = JsonUtil.toJson(dto);
        Request request = new Request(Command.DEPOSIT, cleanAcc);
        request.setAccountId(cleanAcc);
        request.setPayload(payloadJson);
        return send(request);
    }

    /**
     * Rút tiền khỏi tài khoản của chính người dùng (yêu cầu session token + mã PIN).
     */
    public Response withdraw(String accountId, CashDTO dto) {
        if (accountId == null || accountId.trim().isEmpty() || dto == null) {
            return Response.error(null, Status.INVALID_INPUT, "Thông tin rút tiền không hợp lệ!");
        }
        String cleanAcc = accountId.trim();
        String payloadJson = JsonUtil.toJson(dto);
        Request request = new Request(Command.WITHDRAW, cleanAcc);
        request.setAccountId(cleanAcc);
        request.setPayload(payloadJson);
        return send(request);
    }

    public List<Transaction> getRecentTransactions(String accountId) {
        return getTransactions(accountId, 5);
    }

    /** Lấy tối đa {@code limit} giao dịch gần nhất của tài khoản (1..200). */
    public List<Transaction> getTransactions(String accountId, int limit) {
        List<Transaction> list = new ArrayList<>();
        if (accountId == null || accountId.trim().isEmpty()) {
            return list;
        }
        String id = accountId.trim();
        int safeLimit = Math.max(1, Math.min(limit, 200));

        Request request = new Request(Command.GET_TRANSACTIONS, id);
        request.setAccountId(id);
        request.setPayload("{\"accountId\":\"" + id + "\",\"limit\":" + safeLimit + "}");
        Response response = send(request);

        if (response != null && response.getStatus() == Status.SUCCESS && response.getData() != null) {
            String json = response.getData().trim();
            if (json.startsWith("[") && json.endsWith("]")) {
                json = json.substring(1, json.length() - 1).trim();
                if (!json.isEmpty()) {
                    String[] items = json.split("(?<=\\}),\\s*(?=\\{)");
                    for (String item : items) {
                        try {
                            Transaction tx = JsonUtil.fromJson(item, Transaction.class);
                            if (tx != null) {
                                list.add(tx);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }
        return list;
    }

    public void logout() {
        if (this.sessionToken != null) {
            Request request = new Request(Command.LOGOUT, "CLIENT");
            request.setToken(this.sessionToken);
            send(request);
            this.sessionToken = null;
        }
        closeConnection();
    }

    // Tái sử dụng kết nối TCP (Keep-Alive) chống overhead bắt tay 3 bước và cạn kiệt TIME_WAIT (Lỗi 8)
    private Response executeSocketCall(String targetHost, int targetPort, Request request) throws IOException {
        synchronized (socketLock) {
            try {
                ensureConnected(targetHost, targetPort);
                persistentWriter.writeRequest(request);
                Response response = persistentReader.readResponse();
                if (response == null) {
                    closeConnection();
                    throw new IOException("Không nhận được phản hồi từ máy chủ!");
                }
                return response;
            } catch (IOException e) {
                closeConnection();
                throw e;
            }
        }
    }

    private void ensureConnected(String targetHost, int targetPort) throws IOException {
        if (persistentSocket == null || persistentSocket.isClosed() || !persistentSocket.isConnected()) {
            persistentSocket = new Socket();
            persistentSocket.setReuseAddress(true);
            persistentSocket.setTcpNoDelay(true);
            persistentSocket.connect(new InetSocketAddress(targetHost, targetPort), timeoutMs);
            persistentSocket.setSoTimeout(timeoutMs);
            persistentWriter = new MessageWriter(persistentSocket.getOutputStream());
            persistentReader = new MessageReader(persistentSocket.getInputStream());
        }
    }

    public void closeConnection() {
        synchronized (socketLock) {
            try {
                if (persistentWriter != null) persistentWriter.close();
                if (persistentReader != null) persistentReader.close();
                if (persistentSocket != null && !persistentSocket.isClosed()) persistentSocket.close();
            } catch (Exception ignored) {}
            persistentSocket = null;
            persistentWriter = null;
            persistentReader = null;
        }
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public void setSessionToken(String sessionToken) {
        this.sessionToken = sessionToken;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public void setPrimaryPort(int primaryPort) {
        this.primaryPort = primaryPort;
    }
}
