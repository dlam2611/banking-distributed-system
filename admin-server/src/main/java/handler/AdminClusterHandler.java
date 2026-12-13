package handler;

import dto.admin.AdminContainerActionDTO;
import dto.admin.AdminTableQueryDTO;
import model.Request;
import protocol.Status;
import service.AdminClusterService;
import service.AdminSession;
import service.ServiceResult;

/**
 * Handler nhóm hạ tầng: trạng thái cụm, điều khiển container DB, đọc bảng (inspector).
 */
public class AdminClusterHandler {

    private final AdminClusterService clusterService;

    public AdminClusterHandler(AdminClusterService clusterService) {
        this.clusterService = clusterService;
    }

    public ServiceResult status() {
        return clusterService.status();
    }

    public ServiceResult containerAction(Request request, AdminSession session, String clientIp) {
        AdminContainerActionDTO dto = AdminAuthHandler.parsePayload(request, AdminContainerActionDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload điều khiển container không hợp lệ!");
        }
        return clusterService.containerAction(dto, session, clientIp);
    }

    public ServiceResult tableRecords(Request request) {
        AdminTableQueryDTO dto = AdminAuthHandler.parsePayload(request, AdminTableQueryDTO.class);
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Payload truy vấn bảng không hợp lệ!");
        }
        return clusterService.tableRecords(dto);
    }
}
