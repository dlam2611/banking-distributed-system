package handler;

import dto.admin.AdminCreateUserDTO;
import dto.admin.AdminUserStatusDTO;
import model.Request;
import protocol.Status;
import service.AdminSession;
import service.AdminUserService;
import service.ServiceResult;

/**
 * Handler nhóm quản lý tài khoản quản trị.
 */
public class AdminUserHandler {

    private final AdminUserService adminUserService;

    public AdminUserHandler(AdminUserService adminUserService) {
        this.adminUserService = adminUserService;
    }

    public ServiceResult list() {
        return adminUserService.list();
    }

    public ServiceResult create(Request request, AdminSession session, String clientIp) {
        AdminCreateUserDTO dto = AdminAuthHandler.parsePayload(request, AdminCreateUserDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload tạo tài khoản quản trị không hợp lệ!");
        }
        return adminUserService.create(dto, session, clientIp);
    }

    public ServiceResult setStatus(Request request, AdminSession session, String clientIp) {
        AdminUserStatusDTO dto = AdminAuthHandler.parsePayload(request, AdminUserStatusDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload khóa/mở tài khoản quản trị không hợp lệ!");
        }
        return adminUserService.setStatus(dto, session, clientIp);
    }
}
