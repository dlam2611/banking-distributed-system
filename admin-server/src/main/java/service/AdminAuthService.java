package service;

import dto.admin.AdminChangePasswordDTO;
import dto.admin.AdminLoginDTO;
import model.AdminUser;
import protocol.Status;
import repository.AdminAuditRepository;
import repository.AdminDB;
import repository.AdminUserRepository;
import util.JsonUtil;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;

/**
 * Nghiệp vụ xác thực / phiên đăng nhập của tài khoản quản trị.
 * Mật khẩu lưu dạng BCrypt hash; KHÔNG bao giờ log hoặc trả về hash.
 */
public class AdminAuthService {

    /** Tên action ghi audit (contract §7.2). */
    public static final String ACTION_LOGIN = "ADMIN_LOGIN";
    public static final String ACTION_CHANGE_PASSWORD = "ADMIN_CHANGE_PASSWORD";

    private final AdminUserRepository adminUserRepository;
    private final AdminAuditRepository auditRepository;

    public AdminAuthService() {
        this(new AdminUserRepository(), new AdminAuditRepository());
    }

    public AdminAuthService(AdminUserRepository adminUserRepository, AdminAuditRepository auditRepository) {
        this.adminUserRepository = adminUserRepository;
        this.auditRepository = auditRepository;
    }

    public ServiceResult login(AdminLoginDTO dto, String clientIp) {
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu đăng nhập không được để trống!");
        }
        String username = dto.getUsername() != null ? dto.getUsername().trim() : "";
        String password = dto.getPassword();

        if (username.isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Vui lòng nhập tên đăng nhập quản trị!");
        }
        if (password == null || password.isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Vui lòng nhập mật khẩu quản trị!");
        }

        try {
            AdminUser user = adminUserRepository.findByUsername(username);
            if (user == null) {
                writeAudit(null, username, ACTION_LOGIN, username,
                        "Đăng nhập thất bại: tên đăng nhập không tồn tại", "FAILED", clientIp);
                return ServiceResult.error(Status.UNAUTHORIZED, "Tên đăng nhập hoặc mật khẩu không chính xác!");
            }

            if (!AdminPasswordUtil.check(password, user.getPassword())) {
                writeAudit(user.getAdminId(), user.getUsername(), ACTION_LOGIN, username,
                        "Đăng nhập thất bại: sai mật khẩu", "FAILED", clientIp);
                return ServiceResult.error(Status.UNAUTHORIZED, "Tên đăng nhập hoặc mật khẩu không chính xác!");
            }

            if (!AdminUser.STATUS_ACTIVE.equalsIgnoreCase(user.getStatus())) {
                writeAudit(user.getAdminId(), user.getUsername(), ACTION_LOGIN, username,
                        "Đăng nhập thất bại: tài khoản đang bị khóa", "FAILED", clientIp);
                return ServiceResult.error(Status.FORBIDDEN, "Tài khoản quản trị đang bị khóa, vui lòng liên hệ quản trị viên!");
            }

            LocalDateTime now = LocalDateTime.now();
            try {
                adminUserRepository.updateLastLogin(user.getAdminId(), now);
            } catch (SQLException e) {
                System.err.println("[admin-server] Không cập nhật được last_login_at: " + e.getMessage());
            }
            user.setLastLoginAt(now);

            String token = AdminSessionManager.getInstance().createSession(user);
            if (token == null) {
                return ServiceResult.error(Status.INTERNAL_ERROR, "Không tạo được phiên đăng nhập quản trị!");
            }

            writeAudit(user.getAdminId(), user.getUsername(), ACTION_LOGIN, username,
                    "Đăng nhập quản trị thành công", "SUCCESS", clientIp);

            System.out.println("[admin-server] Quản trị [" + user.getUsername() + "] đăng nhập thành công từ " + clientIp + ".");
            return ServiceResult.success("Đăng nhập quản trị thành công!", JsonUtil.toAdminUserJson(user), token);
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi đăng nhập quản trị: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi đăng nhập: " + e.getMessage());
        }
    }

    public ServiceResult logout(String token) {
        AdminSessionManager.getInstance().invalidate(token);
        return ServiceResult.success("Đăng xuất quản trị thành công!", null);
    }

    public ServiceResult profile(AdminSession session) {
        if (session == null) {
            return ServiceResult.error(Status.UNAUTHORIZED, "Phiên đăng nhập không hợp lệ!");
        }
        try {
            AdminUser user = adminUserRepository.findById(session.getAdminId());
            if (user == null) {
                return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy tài khoản quản trị [" + session.getUsername() + "]!");
            }
            return ServiceResult.success("Lấy thông tin quản trị thành công!", JsonUtil.toAdminUserJson(user));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi lấy thông tin quản trị: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi lấy thông tin quản trị: " + e.getMessage());
        }
    }

    public ServiceResult changePassword(AdminSession session, AdminChangePasswordDTO dto) {
        return changePassword(session, dto, null);
    }

    public ServiceResult changePassword(AdminSession session, AdminChangePasswordDTO dto, String clientIp) {
        if (session == null) {
            return ServiceResult.error(Status.UNAUTHORIZED, "Phiên đăng nhập không hợp lệ!");
        }
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu đổi mật khẩu không được để trống!");
        }
        String oldPassword = dto.getOldPassword();
        String newPassword = dto.getNewPassword();

        if (oldPassword == null || oldPassword.isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Vui lòng nhập mật khẩu hiện tại!");
        }
        if (newPassword == null || newPassword.length() < 6) {
            return ServiceResult.error(Status.INVALID_INPUT, "Mật khẩu mới phải có tối thiểu 6 ký tự!");
        }
        if (oldPassword.equals(newPassword)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Mật khẩu mới phải khác mật khẩu hiện tại!");
        }

        try {
            AdminUser user = adminUserRepository.findById(session.getAdminId());
            if (user == null) {
                return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy tài khoản quản trị!");
            }
            if (!AdminPasswordUtil.check(oldPassword, user.getPassword())) {
                return ServiceResult.error(Status.UNAUTHORIZED, "Mật khẩu hiện tại không chính xác!");
            }
            if (!adminUserRepository.updatePassword(user.getAdminId(), AdminPasswordUtil.hash(newPassword))) {
                return ServiceResult.error(Status.INTERNAL_ERROR, "Không cập nhật được mật khẩu quản trị!");
            }
            writeAudit(user.getAdminId(), user.getUsername(), ACTION_CHANGE_PASSWORD, user.getUsername(),
                    "Đổi mật khẩu quản trị thành công", "SUCCESS", clientIp);
            return ServiceResult.success("Đổi mật khẩu quản trị thành công!", null);
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi đổi mật khẩu quản trị: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi đổi mật khẩu: " + e.getMessage());
        }
    }

    /**
     * Ghi audit log với connection riêng (không làm hỏng luồng nghiệp vụ nếu audit lỗi).
     */
    private void writeAudit(String adminId, String adminUsername, String action, String target,
                            String detail, String status, String clientIp) {
        try (Connection conn = AdminDB.getConnection()) {
            auditRepository.insert(conn, adminId, adminUsername, action, target, detail, status, clientIp);
        } catch (SQLException e) {
            System.err.println("[admin-server] Không ghi được audit log [" + action + "]: " + e.getMessage());
        }
    }
}
