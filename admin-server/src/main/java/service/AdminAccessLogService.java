package service;

import dto.admin.AdminAccessLogQueryDTO;
import protocol.Status;
import repository.AccessLogRepository;
import repository.AdminAuditRepository;
import util.JsonUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Nghiệp vụ đọc log hệ thống:
 *  - system_access_logs (log truy cập do các bank server ghi)
 *  - admin_audit_logs  (log thao tác của quản trị viên)
 */
public class AdminAccessLogService {

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 1000;

    private final AccessLogRepository accessLogRepository;
    private final AdminAuditRepository auditRepository;

    public AdminAccessLogService() {
        this(new AccessLogRepository(), new AdminAuditRepository());
    }

    public AdminAccessLogService(AccessLogRepository accessLogRepository, AdminAuditRepository auditRepository) {
        this.accessLogRepository = accessLogRepository;
        this.auditRepository = auditRepository;
    }

    public ServiceResult accessLogs(AdminAccessLogQueryDTO query) {
        AdminAccessLogQueryDTO normalized = normalizeQuery(query);
        try {
            List<Map<String, String>> rows = accessLogRepository.search(normalized);
            if (rows == null) {
                rows = new ArrayList<>();
            }
            return ServiceResult.success("Lấy " + rows.size() + " log truy cập hệ thống thành công!",
                    JsonUtil.toMapListJson(rows));
        } catch (Exception e) {
            System.err.println("[admin-server] Lỗi khi đọc log truy cập: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi đọc log truy cập: " + e.getMessage());
        }
    }

    public ServiceResult auditLogs(AdminAccessLogQueryDTO query) {
        AdminAccessLogQueryDTO normalized = normalizeQuery(query);
        try {
            List<Map<String, String>> rows = auditRepository.findRecent(normalized.getLimit());
            if (rows == null) {
                rows = new ArrayList<>();
            }
            return ServiceResult.success("Lấy " + rows.size() + " log thao tác quản trị thành công!",
                    JsonUtil.toMapListJson(rows));
        } catch (Exception e) {
            System.err.println("[admin-server] Lỗi khi đọc audit log: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi đọc audit log: " + e.getMessage());
        }
    }

    private static AdminAccessLogQueryDTO normalizeQuery(AdminAccessLogQueryDTO query) {
        AdminAccessLogQueryDTO result = query != null ? query : new AdminAccessLogQueryDTO();
        if (result.getLimit() <= 0) {
            result.setLimit(DEFAULT_LIMIT);
        }
        if (result.getLimit() > MAX_LIMIT) {
            result.setLimit(MAX_LIMIT);
        }
        if (result.getCommand() != null && result.getCommand().trim().isEmpty()) {
            result.setCommand(null);
        }
        if (result.getStatus() != null && result.getStatus().trim().isEmpty()) {
            result.setStatus(null);
        }
        if (result.getKeyword() != null && result.getKeyword().trim().isEmpty()) {
            result.setKeyword(null);
        }
        return result;
    }
}
