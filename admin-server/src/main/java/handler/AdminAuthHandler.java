package handler;

import dto.admin.AdminChangePasswordDTO;
import dto.admin.AdminLoginDTO;
import model.Request;
import protocol.Status;
import service.AdminAuthService;
import service.AdminSession;
import service.ServiceResult;
import util.JsonUtil;

/**
 * Handler nhóm xác thực quản trị: đăng nhập / đăng xuất / hồ sơ / đổi mật khẩu.
 */
public class AdminAuthHandler {

    private final AdminAuthService authService;

    public AdminAuthHandler(AdminAuthService authService) {
        this.authService = authService;
    }

    public ServiceResult login(Request request, String clientIp) {
        AdminLoginDTO dto = parsePayload(request, AdminLoginDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload đăng nhập quản trị không hợp lệ!");
        }
        return authService.login(dto, clientIp);
    }

    public ServiceResult logout(Request request) {
        String token = request != null ? request.getToken() : null;
        return authService.logout(token);
    }

    public ServiceResult profile(AdminSession session) {
        return authService.profile(session);
    }

    public ServiceResult changePassword(Request request, AdminSession session, String clientIp) {
        AdminChangePasswordDTO dto = parsePayload(request, AdminChangePasswordDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload đổi mật khẩu không hợp lệ!");
        }
        return authService.changePassword(session, dto, clientIp);
    }

    static <T> T parsePayload(Request request, Class<T> clazz) {
        if (request == null || request.getPayload() == null || request.getPayload().trim().isEmpty()) {
            return null;
        }
        try {
            return JsonUtil.fromJson(request.getPayload(), clazz);
        } catch (Exception e) {
            return null;
        }
    }
}
