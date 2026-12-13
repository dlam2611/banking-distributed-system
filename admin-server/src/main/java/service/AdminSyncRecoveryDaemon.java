package service;

import config.AdminConfig;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Tiến trình nền replay các bản ghi outbox còn PENDING (contract §7.1, §8.3).
 * Chu kỳ đọc từ config `admin.sync.retry.seconds`.
 */
public class AdminSyncRecoveryDaemon {

    private static final int DEFAULT_RETRY_SECONDS = 15;

    private final AdminSyncService syncService;
    private final ScheduledExecutorService scheduler;
    private volatile boolean running;

    public AdminSyncRecoveryDaemon() {
        this(new AdminSyncService());
    }

    public AdminSyncRecoveryDaemon(AdminSyncService syncService) {
        this.syncService = syncService != null ? syncService : new AdminSyncService();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "admin-sync-recovery");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Khởi động và chạy lặp vô hạn cho tới khi stop(). */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        int retrySeconds = getRetrySeconds();
        scheduler.scheduleWithFixedDelay(this::replayTick, retrySeconds, retrySeconds, TimeUnit.SECONDS);
        System.out.println("[admin-server] Đã khởi động tiến trình đồng bộ bù outbox (chu kỳ "
                + retrySeconds + " giây).");
    }

    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        scheduler.shutdownNow();
        System.out.println("[admin-server] Đã dừng tiến trình đồng bộ bù outbox.");
    }

    private void replayTick() {
        if (!running) {
            return;
        }
        try {
            syncService.replayPending();
        } catch (Exception e) {
            // Không để lỗi 1 vòng làm chết daemon
            System.err.println("[Replication] (Lỗi replay outbox PENDING: " + e.getMessage() + ")");
        }
    }

    private int getRetrySeconds() {
        try {
            int seconds = AdminConfig.getInstance().getSyncRetrySeconds();
            return seconds > 0 ? seconds : DEFAULT_RETRY_SECONDS;
        } catch (Exception e) {
            return DEFAULT_RETRY_SECONDS;
        }
    }
}
