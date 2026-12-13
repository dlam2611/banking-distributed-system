package dto.admin;

/**
 * Khóa xác định duy nhất một giao dịch (transaction_id + from_account).
 */
public class AdminTransactionKeyDTO {

    private String transactionId;
    private String fromAccount;

    public AdminTransactionKeyDTO() {
    }

    public AdminTransactionKeyDTO(String transactionId, String fromAccount) {
        this.transactionId = transactionId;
        this.fromAccount = fromAccount;
    }

    public String getTransactionId() {
        return transactionId;
    }

    public void setTransactionId(String transactionId) {
        this.transactionId = transactionId;
    }

    public String getFromAccount() {
        return fromAccount;
    }

    public void setFromAccount(String fromAccount) {
        this.fromAccount = fromAccount;
    }
}
