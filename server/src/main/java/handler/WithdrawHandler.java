package handler;

import model.Request;
import model.Response;
import service.CashService;

/**
 * Xử lý lệnh RÚT TIỀN của khách hàng.
 * Request: accountId = tài khoản bị trừ tiền, token = session token, payload = CashDTO.
 */
public class WithdrawHandler {

    private final CashService cashService;

    public WithdrawHandler(CashService cashService) {
        this.cashService = cashService;
    }

    public Response handle(Request request, String serverId) {
        return DepositHandler.CashHandlerSupport.handle(request, serverId, cashService, false);
    }
}
