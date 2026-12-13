package handler;

import dto.CashDTO;
import model.Request;
import model.Response;
import protocol.Status;
import service.CashService;
import service.ServiceResult;
import util.JsonUtil;

/**
 * Xử lý lệnh NẠP TIỀN của khách hàng.
 * Request: accountId = tài khoản nhận tiền, token = session token, payload = CashDTO.
 */
public class DepositHandler {

    private final CashService cashService;

    public DepositHandler(CashService cashService) {
        this.cashService = cashService;
    }

    public Response handle(Request request, String serverId) {
        return CashHandlerSupport.handle(request, serverId, cashService, true);
    }

    /** Dùng chung logic validate request cho nạp và rút. */
    static class CashHandlerSupport {

        static Response handle(Request request, String serverId, CashService cashService, boolean isDeposit) {
            String action = isDeposit ? "nạp" : "rút";

            if (request == null) {
                Response res = Response.error(null, Status.INVALID_INPUT, "Request không hợp lệ!");
                res.setServerNodeId(serverId);
                return res;
            }

            String accountId = request.getAccountId();
            if (accountId == null || accountId.trim().isEmpty()) {
                Response res = Response.error(request.getRequestId(), Status.INVALID_INPUT,
                        "Thiếu số tài khoản " + action + " tiền!");
                res.setServerNodeId(serverId);
                return res;
            }

            if (!service.SessionManager.getInstance().validateSession(request.getToken(), accountId.trim())) {
                Response res = Response.error(request.getRequestId(), Status.UNAUTHORIZED,
                        "Phiên đăng nhập không hợp lệ hoặc đã hết hạn!");
                res.setServerNodeId(serverId);
                return res;
            }

            if (request.getPayload() == null || request.getPayload().trim().isEmpty()) {
                Response res = Response.error(request.getRequestId(), Status.INVALID_INPUT,
                        "Payload " + action + " tiền không được để trống!");
                res.setServerNodeId(serverId);
                return res;
            }

            try {
                CashDTO dto = JsonUtil.fromJson(request.getPayload(), CashDTO.class);
                if (dto == null) {
                    Response res = Response.error(request.getRequestId(), Status.INVALID_INPUT,
                            "Không thể đọc thông tin " + action + " tiền!");
                    res.setServerNodeId(serverId);
                    return res;
                }

                ServiceResult result = isDeposit
                        ? cashService.deposit(request.getRequestId(), accountId.trim(), dto)
                        : cashService.withdraw(request.getRequestId(), accountId.trim(), dto);

                Response response;
                if (result.isSuccess()) {
                    response = Response.success(request.getRequestId(), result.getMessage(), result.getData());
                } else {
                    response = Response.error(request.getRequestId(), result.getStatus(), result.getMessage());
                }
                response.setServerNodeId(serverId);
                return response;

            } catch (Exception e) {
                System.err.println("[" + serverId + "] Lỗi xử lý " + action + " tiền: " + e.getMessage());
                Response res = Response.error(request.getRequestId(), Status.INTERNAL_ERROR,
                        "Lỗi máy chủ khi " + action + " tiền: " + e.getMessage());
                res.setServerNodeId(serverId);
                return res;
            }
        }
    }
}
