package service;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class SessionManager {

    private static final SessionManager INSTANCE = new SessionManager();
    private static final int DEFAULT_TIMEOUT_MINUTES = 30;

    // Lưu trữ token -> ClientSession
    private final Map<String, ClientSessionInfo> sessions = new ConcurrentHashMap<>();

    private SessionManager() {}

    public static SessionManager getInstance() {
        return INSTANCE;
    }

    public static class ClientSessionInfo {
        private final String token;
        private final String accountId;
        private final LocalDateTime createdAt;
        private volatile LocalDateTime expiresAt;

        public ClientSessionInfo(String token, String accountId, int timeoutMinutes) {
            this.token = token;
            this.accountId = accountId;
            this.createdAt = LocalDateTime.now();
            this.expiresAt = this.createdAt.plusMinutes(timeoutMinutes);
        }

        public String getToken() { return token; }
        public String getAccountId() { return accountId; }
        public boolean isExpired() { return LocalDateTime.now().isAfter(expiresAt); }
        public void refresh(int timeoutMinutes) { this.expiresAt = LocalDateTime.now().plusMinutes(timeoutMinutes); }
    }

    public String createSession(String accountId) {
        if (accountId == null || accountId.trim().isEmpty()) {
            return null;
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        ClientSessionInfo info = new ClientSessionInfo(token, accountId.trim(), DEFAULT_TIMEOUT_MINUTES);
        sessions.put(token, info);
        return token;
    }

    public boolean validateSession(String token, String accountId) {
        if (token == null || token.trim().isEmpty() || accountId == null || accountId.trim().isEmpty()) {
            return false;
        }
        ClientSessionInfo info = sessions.get(token.trim());
        if (info == null) {
            return false;
        }
        if (info.isExpired()) {
            sessions.remove(token.trim());
            return false;
        }
        if (!info.getAccountId().equalsIgnoreCase(accountId.trim())) {
            return false;
        }
        // Gia hạn session sau mỗi thao tác hợp lệ
        info.refresh(DEFAULT_TIMEOUT_MINUTES);
        return true;
    }

    public void invalidate(String token) {
        if (token != null) {
            sessions.remove(token.trim());
        }
    }
}

