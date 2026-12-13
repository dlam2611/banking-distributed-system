package handler;

import dto.admin.AdminAccountQueryDTO;
import dto.admin.AdminAccountStatusDTO;
import dto.admin.AdminAdjustBalanceDTO;
import dto.admin.AdminCreateAccountDTO;
import dto.admin.AdminResetPinDTO;
import dto.admin.AdminUpdateAccountDTO;
import model.Request;
import protocol.Status;
import service.AdminAccountService;
import service.AdminSession;
import service.ServiceResult;
import util.JsonUtil;

import java.util.Map;

/**
 * Handler nhóm quản lý tài khoản khách hàng.
 * Handler chỉ parse payload và gọi service - không chứa SQL/nghiệp vụ dữ liệu.
 */
public class AdminAccountHandler {

    private final AdminAccountService accountService;

    public AdminAccountHandler(AdminAccountService accountService) {
        this.accountService = accountService;
    }

    public ServiceResult list(Request request) {
        AdminAccountQueryDTO dto = AdminAuthHandler.parsePayload(request, AdminAccountQueryDTO.class);
        return accountService.list(dto);
    }

    public ServiceResult get(Request request) {
        return accountService.get(extractAccountId(request));
    }

    public ServiceResult create(Request request, AdminSession session, String clientIp) {
        AdminCreateAccountDTO dto = AdminAuthHandler.parsePayload(request, AdminCreateAccountDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload tạo tài khoản không hợp lệ!");
        }
        return accountService.create(dto, session, clientIp);
    }

    public ServiceResult update(Request request, AdminSession session, String clientIp) {
        AdminUpdateAccountDTO dto = AdminAuthHandler.parsePayload(request, AdminUpdateAccountDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload cập nhật tài khoản không hợp lệ!");
        }
        return accountService.update(dto, session, clientIp);
    }

    public ServiceResult setStatus(Request request, AdminSession session, String clientIp) {
        AdminAccountStatusDTO dto = AdminAuthHandler.parsePayload(request, AdminAccountStatusDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload khóa/mở tài khoản không hợp lệ!");
        }
        return accountService.setStatus(dto, session, clientIp);
    }

    public ServiceResult resetPin(Request request, AdminSession session, String clientIp) {
        AdminResetPinDTO dto = AdminAuthHandler.parsePayload(request, AdminResetPinDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload đặt lại PIN không hợp lệ!");
        }
        return accountService.resetPin(dto, session, clientIp);
    }

    public ServiceResult resetLogin(Request request, AdminSession session, String clientIp) {
        return accountService.resetLogin(extractAccountId(request), session, clientIp);
    }

    public ServiceResult adjustBalance(Request request, AdminSession session, String clientIp) {
        AdminAdjustBalanceDTO dto = AdminAuthHandler.parsePayload(request, AdminAdjustBalanceDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload điều chỉnh số dư không hợp lệ!");
        }
        return accountService.adjustBalance(dto, session, clientIp);
    }

    /** Lấy accountId từ request.accountId, nếu trống thì đọc từ payload (hỗ trợ cả 2 kiểu client). */
    private static String extractAccountId(Request request) {
        if (request == null) {
            return null;
        }
        String accountId = request.getAccountId();
        if (accountId != null && !accountId.trim().isEmpty()) {
            return accountId.trim();
        }
        if (request.getPayload() == null || request.getPayload().trim().isEmpty()) {
            return null;
        }
        try {
            Map<String, String> payload = JsonUtil.parseJsonToMap(request.getPayload());
            String fromPayload = payload.get("accountId");
            if (fromPayload == null || fromPayload.trim().isEmpty()) {
                // Một số client cũ gửi payload là chuỗi số tài khoản thuần
                String raw = request.getPayload().trim();
                if (raw.matches("^[0-9]{6,20}$")) {
                    return raw;
                }
                return null;
            }
            return fromPayload.trim();
        } catch (Exception e) {
            return null;
        }
    }
}
