package service;

import model.AdminUser;

import java.time.LocalDateTime;

/**
 * Phiên đăng nhập của tài khoản quản trị (admin-users).
 * Chỉ giữ thông tin tối thiểu cần cho phân quyền, KHÔNG chứa mật khẩu/hash.
 */
public class AdminSession {

    private final String token;
    private final String adminId;
    private final String username;
    private final String role;
    private final LocalDateTime createdAt;
    private volatile LocalDateTime expiresAt;

    public AdminSession(String token, String adminId, String username, String role, int timeoutMinutes) {
        this.token = token;
        this.adminId = adminId;
        this.username = username;
        this.role = role;
        this.createdAt = LocalDateTime.now();
        this.expiresAt = this.createdAt.plusMinutes(timeoutMinutes);
    }

    public String getToken() {
        return token;
    }

    public String getAdminId() {
        return adminId;
    }

    public String getUsername() {
        return username;
    }

    public String getRole() {
        return role;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getExpiresAt() {
        return expiresAt;
    }

    public boolean isExpired() {
        return LocalDateTime.now().isAfter(expiresAt);
    }

    public boolean isAdmin() {
        return AdminUser.ROLE_ADMIN.equalsIgnoreCase(role);
    }

    /** Gia hạn phiên sau mỗi thao tác hợp lệ (sliding expiration). */
    public void refresh(int timeoutMinutes) {
        this.expiresAt = LocalDateTime.now().plusMinutes(timeoutMinutes);
    }
}
