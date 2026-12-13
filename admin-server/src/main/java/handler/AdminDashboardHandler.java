package handler;

import service.AdminDashboardService;
import service.ServiceResult;

/**
 * Handler số liệu tổng quan (Dashboard).
 */
public class AdminDashboardHandler {

    private final AdminDashboardService dashboardService;

    public AdminDashboardHandler(AdminDashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    public ServiceResult stats() {
        return dashboardService.stats();
    }
}
