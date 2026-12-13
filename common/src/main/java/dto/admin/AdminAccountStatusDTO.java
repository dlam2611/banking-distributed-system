package dto.admin;

/**
 * Payload khóa / mở khóa tài khoản khách hàng.
 */
public class AdminAccountStatusDTO {

    private String accountId;
    private String status;
    private String reason;

    public AdminAccountStatusDTO() {
    }

    public AdminAccountStatusDTO(String accountId, String status, String reason) {
        this.accountId = accountId;
        this.status = status;
        this.reason = reason;
    }

    public String getAccountId() {
        return accountId;
    }

    public void setAccountId(String accountId) {
        this.accountId = accountId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
