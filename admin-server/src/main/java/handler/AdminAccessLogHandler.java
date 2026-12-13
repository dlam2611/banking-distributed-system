package handler;

import dto.admin.AdminAccessLogQueryDTO;
import model.Request;
import service.AdminAccessLogService;
import service.ServiceResult;

/**
 * Handler nhóm đọc log truy cập hệ thống và log thao tác quản trị.
 */
public class AdminAccessLogHandler {

    private final AdminAccessLogService accessLogService;

    public AdminAccessLogHandler(AdminAccessLogService accessLogService) {
        this.accessLogService = accessLogService;
    }

    public ServiceResult accessLogs(Request request) {
        AdminAccessLogQueryDTO dto = AdminAuthHandler.parsePayload(request, AdminAccessLogQueryDTO.class);
        return accessLogService.accessLogs(dto);
    }

    public ServiceResult auditLogs(Request request) {
        AdminAccessLogQueryDTO dto = AdminAuthHandler.parsePayload(request, AdminAccessLogQueryDTO.class);
        return accessLogService.auditLogs(dto);
    }
}
