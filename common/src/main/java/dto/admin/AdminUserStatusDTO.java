package dto.admin;

/**
 * Payload khóa / mở khóa tài khoản quản trị.
 */
public class AdminUserStatusDTO {

    private String adminId;
    private String status;

    public AdminUserStatusDTO() {
    }

    public AdminUserStatusDTO(String adminId, String status) {
        this.adminId = adminId;
        this.status = status;
    }

    public String getAdminId() {
        return adminId;
    }

    public void setAdminId(String adminId) {
        this.adminId = adminId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }
}
