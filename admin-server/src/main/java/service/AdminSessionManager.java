package service;

import config.AdminConfig;
import model.AdminUser;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Quản lý session token của admin console.
 * - Token sinh ngẫu nhiên khi đăng nhập, lưu in-memory.
 * - Timeout theo config `admin.session.timeout.minutes`.
 * - Mỗi lần validate hợp lệ sẽ tự động gia hạn (sliding expiration).
 */
public class AdminSessionManager {

    private static final AdminSessionManager INSTANCE = new AdminSessionManager();
    private static final int DEFAULT_TIMEOUT_MINUTES = 60;

    // token -> phiên đăng nhập
    private final Map<String, AdminSession> sessions = new ConcurrentHashMap<>();

    private AdminSessionManager() {}

    public static AdminSessionManager getInstance() {
        return INSTANCE;
    }

    /** Tạo phiên mới cho admin sau khi đăng nhập thành công, trả về token. */
    public String createSession(AdminUser user) {
        if (user == null || isBlank(user.getAdminId())) {
            return null;
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        AdminSession session = new AdminSession(
                token,
                user.getAdminId(),
                user.getUsername(),
                user.getRole(),
                getTimeoutMinutes()
        );
        sessions.put(token, session);
        return token;
    }

    /** Kiểm tra token; trả về AdminSession nếu hợp lệ (đồng thời gia hạn), null nếu không. */
    public AdminSession validate(String token) {
        if (isBlank(token)) {
            return null;
        }
        String key = token.trim();
        AdminSession session = sessions.get(key);
        if (session == null) {
            return null;
        }
        if (session.isExpired()) {
            sessions.remove(key);
            return null;
        }
        // Gia hạn phiên sau mỗi thao tác hợp lệ
        session.refresh(getTimeoutMinutes());
        return session;
    }

    /** Hủy phiên khi đăng xuất hoặc token bị thu hồi. */
    public void invalidate(String token) {
        if (!isBlank(token)) {
            sessions.remove(token.trim());
        }
    }

    /** Số phiên đang được quản lý (dùng cho log/dashboard). */
    public int getSessionCount() {
        // Dọn các phiên đã hết hạn trước khi đếm
        LocalDateTime now = LocalDateTime.now();
        sessions.entrySet().removeIf(e -> now.isAfter(e.getValue().getExpiresAt()));
        return sessions.size();
    }

    private int getTimeoutMinutes() {
        try {
            int timeout = AdminConfig.getInstance().getSessionTimeoutMinutes();
            return timeout > 0 ? timeout : DEFAULT_TIMEOUT_MINUTES;
        } catch (Exception e) {
            // Không để lỗi cấu hình làm chết luồng đăng nhập
            return DEFAULT_TIMEOUT_MINUTES;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
