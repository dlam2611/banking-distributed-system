package service;

import dto.admin.AdminCreateUserDTO;
import dto.admin.AdminUserStatusDTO;
import model.AdminUser;
import protocol.Status;
import repository.AdminAuditRepository;
import repository.AdminDB;
import repository.AdminUserRepository;
import util.JsonUtil;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Nghiệp vụ quản lý tài khoản quản trị (admin_users - chỉ tồn tại trên coordinator).
 * Không đồng bộ sang standby vì bảng không phân mảnh.
 */
public class AdminUserService {

    /** Tên action ghi audit (contract §7.2). */
    public static final String ACTION_USER_CREATE = "ADMIN_USER_CREATE";
    public static final String ACTION_USER_STATUS = "ADMIN_USER_STATUS";

    private static final Set<String> ALLOWED_ROLES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            AdminUser.ROLE_ADMIN, AdminUser.ROLE_OPERATOR, AdminUser.ROLE_VIEWER
    )));

    private final AdminUserRepository adminUserRepository;
    private final AdminAuditRepository auditRepository;

    public AdminUserService() {
        this(new AdminUserRepository(), new AdminAuditRepository());
    }

    public AdminUserService(AdminUserRepository adminUserRepository, AdminAuditRepository auditRepository) {
        this.adminUserRepository = adminUserRepository;
        this.auditRepository = auditRepository;
    }

    public ServiceResult list() {
        try {
            List<AdminUser> users = adminUserRepository.findAll();
            if (users == null) {
                users = new ArrayList<>();
            }
            return ServiceResult.success("Lấy danh sách " + users.size() + " tài khoản quản trị thành công!",
                    JsonUtil.toAdminUserListJson(users));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi lấy danh sách quản trị: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi lấy danh sách quản trị: " + e.getMessage());
        }
    }

    public ServiceResult create(AdminCreateUserDTO dto, AdminSession session, String clientIp) {
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu tạo tài khoản quản trị không được để trống!");
        }
        String username = dto.getUsername() != null ? dto.getUsername().trim() : "";
        if (!username.matches("^[a-zA-Z0-9_.-]{3,64}$")) {
            return ServiceResult.error(Status.INVALID_INPUT,
                    "Tên đăng nhập chỉ gồm chữ, số và ký tự _ . - (từ 3 đến 64 ký tự)!");
        }
        if (dto.getPassword() == null || dto.getPassword().length() < 6) {
            return ServiceResult.error(Status.INVALID_INPUT, "Mật khẩu phải có tối thiểu 6 ký tự!");
        }
        String fullName = dto.getFullName() != null ? dto.getFullName().trim() : "";
        if (fullName.isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Họ và tên không được để trống!");
        }
        String role = dto.getRole() != null ? dto.getRole().trim().toUpperCase() : AdminUser.ROLE_ADMIN;
        if (!ALLOWED_ROLES.contains(role)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Vai trò không hợp lệ (chỉ hỗ trợ ADMIN, OPERATOR, VIEWER)!");
        }

        try {
            if (adminUserRepository.existsByUsername(username)) {
                return ServiceResult.error(Status.DUPLICATE, "Tên đăng nhập quản trị [" + username + "] đã tồn tại!");
            }

            AdminUser user = new AdminUser(
                    UUID.randomUUID().toString(),
                    username,
                    AdminPasswordUtil.hash(dto.getPassword()),
                    fullName,
                    role,
                    AdminUser.STATUS_ACTIVE,
                    LocalDateTime.now(),
                    null
            );
            if (!adminUserRepository.insert(user)) {
                return ServiceResult.error(Status.INTERNAL_ERROR, "Không thể lưu tài khoản quản trị vào cơ sở dữ liệu!");
            }

            writeAudit(session, ACTION_USER_CREATE, username,
                    "Tạo tài khoản quản trị: " + username + " (" + fullName + "), vai trò: " + role,
                    "SUCCESS", clientIp);

            // Bảng admin_users không phân mảnh → không có bản đồng bộ standby
            return ServiceResult.success("Tạo tài khoản quản trị [" + username + "] thành công!",
                    JsonUtil.toMapListJson(new ArrayList<>()));
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                return ServiceResult.error(Status.DUPLICATE, "Tên đăng nhập quản trị [" + username + "] đã tồn tại!");
            }
            System.err.println("[admin-server] Lỗi SQL khi tạo tài khoản quản trị: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi tạo tài khoản quản trị: " + e.getMessage());
        }
    }

    public ServiceResult setStatus(AdminUserStatusDTO dto, AdminSession session, String clientIp) {
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu khóa/mở tài khoản quản trị không được để trống!");
        }
        String adminId = dto.getAdminId() != null ? dto.getAdminId().trim() : "";
        if (adminId.isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Mã tài khoản quản trị không được để trống!");
        }
        String status = dto.getStatus() != null ? dto.getStatus().trim().toUpperCase() : "";
        if (!AdminUser.STATUS_ACTIVE.equals(status) && !AdminUser.STATUS_LOCKED.equals(status)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Trạng thái phải là ACTIVE hoặc LOCKED!");
        }
        if (session != null && adminId.equalsIgnoreCase(session.getAdminId())) {
            return ServiceResult.error(Status.FORBIDDEN, "Không thể tự khóa tài khoản quản trị của chính mình!");
        }

        try {
            AdminUser target = adminUserRepository.findById(adminId);
            if (target == null) {
                return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy tài khoản quản trị [" + adminId + "]!");
            }
            if (!adminUserRepository.updateStatus(adminId, status)) {
                return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy tài khoản quản trị [" + adminId + "]!");
            }

            writeAudit(session, ACTION_USER_STATUS, target.getUsername(),
                    (AdminUser.STATUS_ACTIVE.equals(status) ? "Mở khóa" : "Khóa")
                            + " tài khoản quản trị: " + target.getUsername(),
                    "SUCCESS", clientIp);

            // Nếu khóa chính mình thì phiên hiện tại cũng bị hủy (đã chặn ở trên, phòng thủ thêm)
            if (session != null && AdminUser.STATUS_LOCKED.equals(status)
                    && target.getUsername() != null && target.getUsername().equalsIgnoreCase(session.getUsername())) {
                AdminSessionManager.getInstance().invalidate(session.getToken());
            }

            String message = (AdminUser.STATUS_ACTIVE.equals(status) ? "Mở khóa" : "Khóa")
                    + " tài khoản quản trị [" + target.getUsername() + "] thành công!";
            return ServiceResult.success(message, JsonUtil.toMapListJson(new ArrayList<>()));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi đổi trạng thái quản trị: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi đổi trạng thái quản trị: " + e.getMessage());
        }
    }

    private void writeAudit(AdminSession session, String action, String target, String detail,
                            String status, String clientIp) {
        try (Connection conn = AdminDB.getConnection()) {
            auditRepository.insert(conn,
                    session != null ? session.getAdminId() : null,
                    session != null ? session.getUsername() : null,
                    action, target, detail, status, clientIp);
        } catch (SQLException e) {
            System.err.println("[admin-server] Không ghi được audit log [" + action + "]: " + e.getMessage());
        }
    }
}
