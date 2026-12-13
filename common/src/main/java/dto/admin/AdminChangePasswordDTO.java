package dto.admin;

/**
 * Payload đổi mật khẩu của quản trị viên đang đăng nhập.
 */
public class AdminChangePasswordDTO {

    private String oldPassword;
    private String newPassword;

    public AdminChangePasswordDTO() {
    }

    public AdminChangePasswordDTO(String oldPassword, String newPassword) {
        this.oldPassword = oldPassword;
        this.newPassword = newPassword;
    }

    public String getOldPassword() {
        return oldPassword;
    }

    public void setOldPassword(String oldPassword) {
        this.oldPassword = oldPassword;
    }

    public String getNewPassword() {
        return newPassword;
    }

    public void setNewPassword(String newPassword) {
        this.newPassword = newPassword;
    }
}
