package network;

import model.Request;
import model.Response;
import model.ServerNode;
import protocol.Status;
import router.ConsistentHashStrategy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

public class TcpForwarder {

    private final ConsistentHashStrategy routingStrategy;
    private final int timeoutMs;

    public TcpForwarder(ConsistentHashStrategy routingStrategy, int timeoutMs) {
        this.routingStrategy = routingStrategy;
        this.timeoutMs = timeoutMs;
    }

    public Response forward(Request request, ServerNode primaryNode) {
        if (primaryNode == null) {
            return Response.error(request != null ? request.getRequestId() : null,
                    Status.SERVER_UNAVAILABLE, "No server available");
        }

        Response response = send(request, primaryNode);
        if (response == null || response.getStatus() == Status.SERVER_UNAVAILABLE) {
            primaryNode.setHealthy(false);
            ServerNode backup = selectBackup(primaryNode);
            if (backup != null) {
                response = send(request, backup);
                if (response != null && response.getServerNodeId() == null) {
                    response.setServerNodeId(backup.getId());
                }
            }
        } else if (response.getStatus() == Status.UNAUTHORIZED) {
            // Session (token) chi luu trong bo nho cua MOT Bank Server. Neu request duoc dinh tuyen
            // sang node khac (vd: LOGIN dinh tuyen theo CCCD con TRANSFER dinh tuyen theo so tai khoan),
            // node hien tai se tra UNAUTHORIZED. Thu lai 1 lan tren node khac de giu phien lam viec.
            ServerNode backup = selectBackup(primaryNode);
            if (backup != null) {
                Response retry = send(request, backup);
                if (retry != null && retry.getStatus() != Status.UNAUTHORIZED) {
                    System.err.println("[LB] " + request.getCommand() + " key=" + request.getRoutingKey()
                            + ": phien khong co tren " + primaryNode.getId()
                            + ", chuyen sang " + backup.getId() + " -> " + retry.getStatus());
                    response = retry;
                }
            }
        }
        return response != null ? response : Response.error(
                request != null ? request.getRequestId() : null,
                Status.SERVER_UNAVAILABLE, "Server unreachable");
    }

    /** Chon mot node con lai dang healthy (khac node vua xu ly) de thu lai. */
    private ServerNode selectBackup(ServerNode primaryNode) {
        for (ServerNode node : routingStrategy.getAllServers()) {
            if (node == null || node.equals(primaryNode) || !node.isHealthy()) {
                continue;
            }
            return node;
        }
        return null;
    }

    private Response send(Request request, ServerNode node) {
        try (Socket socket = new Socket()) {
            socket.setSoTimeout(timeoutMs);
            socket.connect(new InetSocketAddress(node.getHost(), node.getPort()), timeoutMs);

            try (MessageWriter writer = new MessageWriter(socket.getOutputStream());
                 MessageReader reader = new MessageReader(socket.getInputStream())) {

                writer.writeRequest(request);
                Response response = reader.readResponse();
                if (response != null && response.getServerNodeId() == null) {
                    response.setServerNodeId(node.getId());
                }
                return response;
            }
        } catch (IOException e) {
            return null;
        }
    }
}
