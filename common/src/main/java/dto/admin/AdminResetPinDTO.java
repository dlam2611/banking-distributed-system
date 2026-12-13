package dto.admin;

/**
 * Payload đặt lại mã PIN cho tài khoản khách hàng.
 */
public class AdminResetPinDTO {

    private String accountId;
    private String newPin;

    public AdminResetPinDTO() {
    }

    public AdminResetPinDTO(String accountId, String newPin) {
        this.accountId = accountId;
        this.newPin = newPin;
    }

    public String getAccountId() {
        return accountId;
    }

    public void setAccountId(String accountId) {
        this.accountId = accountId;
    }

    public String getNewPin() {
        return newPin;
    }

    public void setNewPin(String newPin) {
        this.newPin = newPin;
    }
}
