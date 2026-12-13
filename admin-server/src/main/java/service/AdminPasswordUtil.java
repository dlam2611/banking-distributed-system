package service;

import org.mindrot.jbcrypt.BCrypt;

/**
 * Băm / kiểm tra mật khẩu và PIN bằng BCrypt cho module admin-server.
 * Cùng thông số với module server (12 vòng) để dữ liệu tương thích.
 * KHÔNG log giá trị mật khẩu/PIN/hash ở bất kỳ đâu.
 */
public final class AdminPasswordUtil {

    private static final int LOG_ROUNDS = 12;

    private AdminPasswordUtil() {}

    public static String hash(String plainValue) {
        if (plainValue == null) {
            return null;
        }
        return BCrypt.hashpw(plainValue, BCrypt.gensalt(LOG_ROUNDS));
    }

    /**
     * Chỉ chấp nhận hash BCrypt; mật khẩu lưu dạng thô (legacy) bị coi là không hợp lệ
     * (giống server/util/PasswordUtil để loại bỏ hoàn toàn so sánh chuỗi thô).
     */
    public static boolean check(String plainValue, String storedHash) {
        if (plainValue == null || storedHash == null) {
            return false;
        }
        if (!isBCryptHash(storedHash)) {
            return false;
        }
        try {
            return BCrypt.checkpw(plainValue, storedHash);
        } catch (Exception e) {
            System.err.println("[admin-server] Lỗi kiểm tra BCrypt hash: " + e.getMessage());
            return false;
        }
    }

    public static boolean isBCryptHash(String value) {
        if (value == null || value.length() < 59) {
            return false;
        }
        return value.startsWith("$2a$") || value.startsWith("$2b$") || value.startsWith("$2y$");
    }
}
