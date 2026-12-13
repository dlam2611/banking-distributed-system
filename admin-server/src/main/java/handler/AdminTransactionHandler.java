package handler;

import dto.admin.AdminTransactionKeyDTO;
import dto.admin.AdminTransactionQueryDTO;
import model.Request;
import protocol.Status;
import service.AdminTransactionService;
import service.ServiceResult;

/**
 * Handler nhóm tra cứu lịch sử giao dịch.
 */
public class AdminTransactionHandler {

    private final AdminTransactionService transactionService;

    public AdminTransactionHandler(AdminTransactionService transactionService) {
        this.transactionService = transactionService;
    }

    public ServiceResult list(Request request) {
        AdminTransactionQueryDTO dto = AdminAuthHandler.parsePayload(request, AdminTransactionQueryDTO.class);
        return transactionService.list(dto);
    }

    public ServiceResult get(Request request) {
        AdminTransactionKeyDTO dto = AdminAuthHandler.parsePayload(request, AdminTransactionKeyDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload chi tiết giao dịch không hợp lệ!");
        }
        return transactionService.get(dto);
    }

    public ServiceResult summary(Request request) {
        AdminTransactionQueryDTO dto = AdminAuthHandler.parsePayload(request, AdminTransactionQueryDTO.class);
        return transactionService.summary(dto);
    }
}
