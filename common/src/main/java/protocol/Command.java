package protocol;

public enum Command {
    REGISTER,
    LOGIN,
    LOGOUT,
    TRANSFER,
    DEPOSIT,
    WITHDRAW,
    CHECK_ACCOUNT,
    GET_TRANSACTIONS,
    PING,

    // ===== Lệnh dành riêng cho Admin Server (module admin-server) =====
    ADMIN_LOGIN,
    ADMIN_LOGOUT,
    ADMIN_PROFILE,
    ADMIN_CHANGE_PASSWORD,

    ADMIN_USER_LIST,
    ADMIN_USER_CREATE,
    ADMIN_USER_STATUS,

    ADMIN_ACCOUNT_LIST,
    ADMIN_ACCOUNT_GET,
    ADMIN_ACCOUNT_CREATE,
    ADMIN_ACCOUNT_UPDATE,
    ADMIN_ACCOUNT_STATUS,
    ADMIN_ACCOUNT_RESET_PIN,
    ADMIN_ACCOUNT_RESET_LOGIN,
    ADMIN_ACCOUNT_ADJUST_BALANCE,

    ADMIN_TX_LIST,
    ADMIN_TX_GET,
    ADMIN_TX_SUMMARY,

    ADMIN_ACCESS_LOG_LIST,
    ADMIN_AUDIT_LOG_LIST,

    ADMIN_CLUSTER_STATUS,
    ADMIN_CONTAINER_ACTION,
    ADMIN_TABLE_RECORDS,

    ADMIN_DASHBOARD_STATS,
    ADMIN_SYNC_RECONCILE;

    public static Command fromString(String text) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        for (Command c : Command.values()) {
            if (c.name().equalsIgnoreCase(text.trim())) {
                return c;
            }
        }
        return null;
    }
}
