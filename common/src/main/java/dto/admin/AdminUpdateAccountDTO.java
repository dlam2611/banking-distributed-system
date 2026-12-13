package dto.admin;

/**
 * Payload cập nhật hồ sơ tài khoản khách hàng.
 */
public class AdminUpdateAccountDTO {

    private String accountId;
    private String fullName;
    private String cccd;
    private String phone;

    public AdminUpdateAccountDTO() {
    }

    public String getAccountId() {
        return accountId;
    }

    public void setAccountId(String accountId) {
        this.accountId = accountId;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String fullName) {
        this.fullName = fullName;
    }

    public String getCccd() {
        return cccd;
    }

    public void setCccd(String cccd) {
        this.cccd = cccd;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }
}
