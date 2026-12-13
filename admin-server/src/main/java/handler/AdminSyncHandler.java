package handler;

import service.AdminSession;
import service.AdminSyncService;
import service.ServiceResult;
import util.JsonUtil;

import java.util.List;
import java.util.Map;

/**
 * Handler nhóm đồng bộ dữ liệu (đối soát coordinator ↔ standby).
 * Service tự ghi audit SYNC_RECONCILE; handler map kết quả → ServiceResult.
 */
public class AdminSyncHandler {

    private final AdminSyncService syncService;

    public AdminSyncHandler(AdminSyncService syncService) {
        this.syncService = syncService;
    }

    public ServiceResult reconcile(AdminSession session, String clientIp) {
        List<Map<String, String>> rows = syncService.reconcile(session, clientIp);
        return ServiceResult.success("Đối soát đồng bộ hoàn tất!", JsonUtil.toMapListJson(rows));
    }
}
