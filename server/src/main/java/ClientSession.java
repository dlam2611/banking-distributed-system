import java.time.LocalDateTime;

public class ClientSession {
    private final String token;
    private final String accountId;
    private final LocalDateTime createdAt;
    private LocalDateTime expiresAt;

    public ClientSession(String token, String accountId, int timeoutMinutes) {
        this.token = token;
        this.accountId = accountId;
        this.createdAt = LocalDateTime.now();
        this.expiresAt = this.createdAt.plusMinutes(timeoutMinutes);
    }

    public String getToken() {
        return token;
    }

    public String getAccountId() {
        return accountId;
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

    public void refresh(int timeoutMinutes) {
        this.expiresAt = LocalDateTime.now().plusMinutes(timeoutMinutes);
    }
}
