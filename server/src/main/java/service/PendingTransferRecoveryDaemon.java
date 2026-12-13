package service;

import repository.PendingTransfer;
import repository.PendingTransferRepository;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Daemon hoàn tất / hoàn tiền các giao dịch chuyển tiền LIÊN CỤM bị treo
 * (do một vùng dữ liệu gián đoạn giữa chừng).
 */
public class PendingTransferRecoveryDaemon {

    private static final long INTERVAL_SECONDS = 5;
    private static final long INITIAL_DELAY_SECONDS = 10;

    private final ScheduledExecutorService scheduler;
    private final CrossClusterTransferService transferService = new CrossClusterTransferService();
    private final PendingTransferRepository repository = new PendingTransferRepository();

    public PendingTransferRecoveryDaemon() {
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "PendingTransferRecovery");
            t.setDaemon(true);
            return t;
        });
    }

    public void start() {
        scheduler.scheduleWithFixedDelay(this::runOnce, INITIAL_DELAY_SECONDS, INTERVAL_SECONDS, TimeUnit.SECONDS);
        System.out.println("[CrossTransfer] Đã khởi động daemon hoàn tất/hoàn tiền giao dịch liên cụm (chu kỳ "
                + INTERVAL_SECONDS + "s).");
    }

    private void runOnce() {
        try {
            List<PendingTransfer> pending = repository.findRecoverable(20);
            for (PendingTransfer transfer : pending) {
                transferService.resume(transfer);
            }
        } catch (Throwable t) {
            System.err.println("[CrossTransfer] Lỗi daemon: " + t.getMessage());
        }
    }

    public void stop() {
        scheduler.shutdownNow();
    }
}
