package repository;

/**
 * Bản ghi giao dịch chuyển tiền liên cụm đang được xử lý theo cơ chế bù trừ (Saga).
 * Lưu ở bảng local {@code pending_transfer} trên coordinator.
 */
public class PendingTransfer {

    public static final String STATUS_INIT = "INIT";
    public static final String STATUS_DEBITED = "DEBITED";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_REFUNDING = "REFUNDING";
    public static final String STATUS_REFUNDED = "REFUNDED";
    public static final String STATUS_FAILED = "FAILED";

    private String transferId;
    private String requestId;
    private String fromAccount;
    private String toAccount;
    private java.math.BigDecimal amount;
    private String description;
    private String status;
    private int attempts;
    private String lastError;

    public PendingTransfer() {
    }

    public PendingTransfer(String transferId, String requestId, String fromAccount, String toAccount,
                           java.math.BigDecimal amount, String description, String status) {
        this.transferId = transferId;
        this.requestId = requestId;
        this.fromAccount = fromAccount;
        this.toAccount = toAccount;
        this.amount = amount;
        this.description = description;
        this.status = status;
    }

    public String getTransferId() {
        return transferId;
    }

    public void setTransferId(String transferId) {
        this.transferId = transferId;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public String getFromAccount() {
        return fromAccount;
    }

    public void setFromAccount(String fromAccount) {
        this.fromAccount = fromAccount;
    }

    public String getToAccount() {
        return toAccount;
    }

    public void setToAccount(String toAccount) {
        this.toAccount = toAccount;
    }

    public java.math.BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(java.math.BigDecimal amount) {
        this.amount = amount;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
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

    public boolean isFinal() {
        return STATUS_DONE.equals(status) || STATUS_REFUNDED.equals(status) || STATUS_FAILED.equals(status);
    }
}
