package service;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Tiến trình nền: định kỳ đối soát coordinator ↔ standby (accounts + transactions)
 * và tự sửa lệch — bù cho các thao tác ghi bị lỗi khi standby đang chết.
 */
public class AdminReconcileDaemon {

    private static final long INTERVAL_SECONDS = 60;
    private static final long INITIAL_DELAY_SECONDS = 30;

    private final ScheduledExecutorService scheduler;
    private final AdminSyncService syncService;

    public AdminReconcileDaemon() {
        this(new AdminSyncService());
    }

    public AdminReconcileDaemon(AdminSyncService syncService) {
        this.syncService = syncService;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "AdminReconcileDaemon");
            t.setDaemon(true);
            return t;
        });
    }

    public void start() {
        scheduler.scheduleWithFixedDelay(this::runOnce, INITIAL_DELAY_SECONDS, INTERVAL_SECONDS, TimeUnit.SECONDS);
        System.out.println("[admin-server] Đã khởi động tiến trình đối soát tự động (chu kỳ "
                + INTERVAL_SECONDS + " giây).");
    }

    private void runOnce() {
        try {
            syncService.reconcile();
        } catch (Throwable t) {
            System.err.println("[admin-server] Lỗi đối soát tự động: " + t.getMessage());
        }
    }

    public void stop() {
        scheduler.shutdownNow();
    }
}
