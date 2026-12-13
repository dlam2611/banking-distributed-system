package repository;

import java.time.LocalDateTime;

/**
 * Một bản ghi trong outbox đồng bộ ({@code admin_sync_outbox}).
 *
 * <p>Mỗi thao tác ghi của admin tạo 1 {@code SyncOperation} PENDING trong CÙNG transaction với
 * dữ liệu + audit log; sau khi commit, service gọi dispatch để áp lên node standby tương ứng.</p>
 */
public class SyncOperation {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPLIED = "APPLIED";
    public static final String STATUS_FAILED = "FAILED";

    private String syncId;
    private String operation;
    private String accountId;
    private String targetCluster;
    private String payload;
    private String status;
    private int attempts;
    private String lastError;
    private LocalDateTime createdAt;

    public SyncOperation() {
        this.status = STATUS_PENDING;
        this.attempts = 0;
        this.createdAt = LocalDateTime.now();
    }

    public SyncOperation(String syncId, String operation, String accountId, String targetCluster,
                         String payload, String status, int attempts, String lastError,
                         LocalDateTime createdAt) {
        this.syncId = syncId;
        this.operation = operation;
        this.accountId = accountId;
        this.targetCluster = targetCluster;
        this.payload = payload;
        this.status = status != null ? status : STATUS_PENDING;
        this.attempts = attempts;
        this.lastError = lastError;
        this.createdAt = createdAt != null ? createdAt : LocalDateTime.now();
    }

    public String getSyncId() {
        return syncId;
    }

    public void setSyncId(String syncId) {
        this.syncId = syncId;
    }

    public String getOperation() {
        return operation;
    }

    public void setOperation(String operation) {
        this.operation = operation;
    }

    public String getAccountId() {
        return accountId;
    }

    public void setAccountId(String accountId) {
        this.accountId = accountId;
    }

    public String getTargetCluster() {
        return targetCluster;
    }

    public void setTargetCluster(String targetCluster) {
        this.targetCluster = targetCluster;
    }

    public String getPayload() {
        return payload;
    }

    public void setPayload(String payload) {
        this.payload = payload;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public int getAttempts() {
        return attempts;
    }

    public void setAttempts(int attempts) {
        this.attempts = attempts;
    }

    public String getLastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    @Override
    public String toString() {
        return "SyncOperation{" +
                "syncId='" + syncId + '\'' +
                ", operation='" + operation + '\'' +
                ", accountId='" + accountId + '\'' +
                ", targetCluster='" + targetCluster + '\'' +
                ", status='" + status + '\'' +
                ", attempts=" + attempts +
                ", createdAt=" + createdAt +
                '}';
    }
}
