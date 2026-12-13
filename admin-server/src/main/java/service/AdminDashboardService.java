package service;

import config.AdminConfig;
import protocol.Status;
import repository.AdminAccountRepository;
import repository.AdminClusterRepository;
import repository.AdminReplicationRepository;
import repository.AdminTransactionRepository;
import util.JsonUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Nghiệp vụ số liệu tổng quan cho tab Dashboard của console admin.
 * Response data = mảng object phẳng {metric, value}.
 */
public class AdminDashboardService {

    private static final int TCP_TIMEOUT_MS = 1500;

    private final AdminAccountRepository accountRepository;
    private final AdminTransactionRepository transactionRepository;
    private final AdminReplicationRepository replicationRepository;
    private final AdminClusterRepository clusterRepository;

    public AdminDashboardService() {
        this(new AdminAccountRepository(), new AdminTransactionRepository(),
                new AdminReplicationRepository(), new AdminClusterRepository());
    }

    public AdminDashboardService(AdminAccountRepository accountRepository,
                                 AdminTransactionRepository transactionRepository,
                                 AdminReplicationRepository replicationRepository,
                                 AdminClusterRepository clusterRepository) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
        this.replicationRepository = replicationRepository;
        this.clusterRepository = clusterRepository;
    }

    public ServiceResult stats() {
        String host;
        int coordinatorPort;
        int worker1PrimaryPort;
        int worker1StandbyPort;
        int worker2PrimaryPort;
        int worker2StandbyPort;
        int bankServer1Port;
        int bankServer2Port;
        int loadBalancerPort;
        try {
            AdminConfig config = AdminConfig.getInstance();
            host = config.getDbHost();
            coordinatorPort = config.getDbPort();
            worker1PrimaryPort = config.getWorker1PrimaryPort();
            worker1StandbyPort = config.getWorker1StandbyPort();
            worker2PrimaryPort = config.getWorker2PrimaryPort();
            worker2StandbyPort = config.getWorker2StandbyPort();
            bankServer1Port = config.getBankServer1Port();
            bankServer2Port = config.getBankServer2Port();
            loadBalancerPort = config.getLoadBalancerPort();
        } catch (Exception e) {
            System.err.println("[admin-server] Lỗi đọc cấu hình cho dashboard: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cấu hình khi lấy số liệu tổng quan: " + e.getMessage());
        }

        try {
            int totalAccounts = accountRepository.countAll();
            int activeAccounts = accountRepository.countByStatus("ACTIVE");
            int lockedAccounts = accountRepository.countByStatus("LOCKED");
            int totalTransactions = transactionRepository.countAll();
            int todayTransactions = transactionRepository.countToday();
            int pendingSyncs = replicationRepository.countPending();

            List<Map<String, String>> rows = new ArrayList<>();
            rows.add(metricRow("totalAccounts", String.valueOf(totalAccounts)));
            rows.add(metricRow("activeAccounts", String.valueOf(activeAccounts)));
            rows.add(metricRow("lockedAccounts", String.valueOf(lockedAccounts)));
            rows.add(metricRow("totalTransactions", String.valueOf(totalTransactions)));
            rows.add(metricRow("todayTransactions", String.valueOf(todayTransactions)));
            rows.add(metricRow("pendingSyncs", String.valueOf(pendingSyncs)));
            rows.add(metricRow("citusCoordinator", probe(host, coordinatorPort)));
            rows.add(metricRow("worker1Primary", probe(host, worker1PrimaryPort)));
            rows.add(metricRow("worker1Standby", probe(host, worker1StandbyPort)));
            rows.add(metricRow("worker2Primary", probe(host, worker2PrimaryPort)));
            rows.add(metricRow("worker2Standby", probe(host, worker2StandbyPort)));
            rows.add(metricRow("bankServer1", probe(host, bankServer1Port)));
            rows.add(metricRow("bankServer2", probe(host, bankServer2Port)));
            rows.add(metricRow("loadBalancer", probe(host, loadBalancerPort)));

            return ServiceResult.success("Lấy số liệu tổng quan thành công!", JsonUtil.toMapListJson(rows));
        } catch (Exception e) {
            System.err.println("[admin-server] Lỗi lấy số liệu tổng quan: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi khi lấy số liệu tổng quan: " + e.getMessage());
        }
    }

    private String probe(String host, int port) {
        try {
            boolean open = clusterRepository.isTcpPortOpen(host, port, TCP_TIMEOUT_MS);
            return open ? "ONLINE" : "OFFLINE";
        } catch (Exception e) {
            return "OFFLINE";
        }
    }

    private static Map<String, String> metricRow(String metric, String value) {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("metric", metric);
        row.put("value", value != null ? value : "");
        return row;
    }
}
