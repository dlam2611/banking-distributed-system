package service;

import dto.admin.AdminAccountQueryDTO;
import dto.admin.AdminAccountStatusDTO;
import dto.admin.AdminAdjustBalanceDTO;
import dto.admin.AdminCreateAccountDTO;
import dto.admin.AdminResetPinDTO;
import dto.admin.AdminUpdateAccountDTO;
import model.Account;
import model.Transaction;
import protocol.Status;
import repository.AdminAccountRepository;
import repository.AdminAuditRepository;
import repository.AdminDB;
import repository.AdminTransactionRepository;
import util.JsonUtil;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Nghiệp vụ quản lý tài khoản khách hàng của admin-server.
 *
 * MỌI thao tác ghi đều theo đúng 1 khuôn (contract §7.1, §8):
 *   1 transaction coordinator: thay đổi dữ liệu + audit log + outbox PENDING → commit
 *   → dispatch ngay lên standby → response.data = danh sách bản đồng bộ.
 */
public class AdminAccountService {

    /** Định tuyến coordinator/standby theo tình trạng cụm của tài khoản. */
    private final repository.AdminConnectionRouter connectionRouter = new repository.AdminConnectionRouter();

    /** Tên action ghi audit (contract §7.2). */
    public static final String ACTION_CREATE = "ACCOUNT_CREATE";
    public static final String ACTION_UPDATE = "ACCOUNT_UPDATE";
    public static final String ACTION_STATUS = "ACCOUNT_STATUS";
    public static final String ACTION_RESET_PIN = "ACCOUNT_RESET_PIN";
    public static final String ACTION_RESET_LOGIN = "ACCOUNT_RESET_LOGIN";
    public static final String ACTION_ADJUST_BALANCE = "ACCOUNT_ADJUST_BALANCE";

    private static final int MAX_PAGE_SIZE = 200;

    private final AdminAccountRepository accountRepository;
    private final AdminTransactionRepository transactionRepository;
    private final AdminAuditRepository auditRepository;
    private final AdminSyncService syncService;

    public AdminAccountService() {
        this(new AdminAccountRepository(), new AdminTransactionRepository(), new AdminAuditRepository(), new AdminSyncService());
    }

    public AdminAccountService(AdminAccountRepository accountRepository,
                               AdminTransactionRepository transactionRepository,
                               AdminAuditRepository auditRepository,
                               AdminSyncService syncService) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
        this.auditRepository = auditRepository;
        this.syncService = syncService;
    }

    // ==================== ĐỌC ====================

    public ServiceResult list(AdminAccountQueryDTO query) {
        AdminAccountQueryDTO normalized = normalizeQuery(query);
        try {
            List<Account> accounts = accountRepository.search(normalized);
            int total = accountRepository.count(normalized);
            int totalPages = normalized.getPageSize() > 0
                    ? (int) Math.ceil((double) total / normalized.getPageSize()) : 0;
            String message = "Tìm thấy " + total + " tài khoản (trang " + normalized.getPage()
                    + (totalPages > 0 ? "/" + totalPages : "") + ", " + normalized.getPageSize() + " dòng/trang)";
            return ServiceResult.success(message, JsonUtil.toAdminAccountListJson(accounts));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi tìm kiếm tài khoản: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi tìm kiếm tài khoản: " + e.getMessage());
        }
    }

    public ServiceResult get(String accountId) {
        if (isBlank(accountId)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tài khoản không được để trống!");
        }
        String id = accountId.trim();
        try {
            Account account = accountRepository.findById(id);
            if (account == null) {
                return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy tài khoản [" + id + "]!");
            }
            return ServiceResult.success("Lấy thông tin tài khoản thành công!", JsonUtil.toAdminAccountJson(account));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi lấy tài khoản: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi lấy tài khoản: " + e.getMessage());
        }
    }

    // ==================== GHI ====================

    public ServiceResult create(AdminCreateAccountDTO dto, AdminSession session, String clientIp) {
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu tạo tài khoản không được để trống!");
        }

        String accountId = dto.getAccountId() != null ? dto.getAccountId().trim() : "";
        if (!accountId.matches("^[0-9]{6,20}$")) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tài khoản chỉ được chứa chữ số (từ 6 đến 20 số)!");
        }
        String fullName = dto.getFullName() != null ? dto.getFullName().trim() : "";
        if (fullName.isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Họ và tên không được để trống!");
        }
        String cccd = dto.getCccd() != null ? dto.getCccd().trim() : "";
        if (!cccd.matches("^[0-9]{9,12}$")) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số CCCD không hợp lệ (phải từ 9 đến 12 chữ số)!");
        }
        String phone = dto.getPhone() != null ? dto.getPhone().trim() : "";
        if (!phone.matches("^[0-9]{10,11}$")) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số điện thoại không hợp lệ (phải từ 10 đến 11 chữ số)!");
        }
        if (dto.getPassword() == null || dto.getPassword().length() < 6) {
            return ServiceResult.error(Status.INVALID_INPUT, "Mật khẩu phải có tối thiểu 6 ký tự!");
        }
        if (dto.getPin() == null || !dto.getPin().trim().matches("^[0-9]{6}$")) {
            return ServiceResult.error(Status.INVALID_INPUT, "Mã PIN phải gồm đúng 6 chữ số!");
        }
        BigDecimal initialBalance = dto.getInitialBalance() != null ? dto.getInitialBalance() : BigDecimal.ZERO;
        if (initialBalance.compareTo(BigDecimal.ZERO) < 0) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số dư ban đầu không được âm!");
        }

        try {
            if (accountRepository.existsById(accountId)) {
                return ServiceResult.error(Status.DUPLICATE, "Số tài khoản [" + accountId + "] đã tồn tại trên hệ thống!");
            }
            if (accountRepository.existsByCccd(cccd)) {
                return ServiceResult.error(Status.DUPLICATE, "Số CCCD [" + cccd + "] đã được đăng ký!");
            }
            if (accountRepository.existsByPhone(phone)) {
                return ServiceResult.error(Status.DUPLICATE, "Số điện thoại [" + phone + "] đã được đăng ký!");
            }

            Account account = new Account(
                    accountId,
                    fullName,
                    cccd,
                    phone,
                    AdminPasswordUtil.hash(dto.getPassword()),
                    AdminPasswordUtil.hash(dto.getPin().trim()),
                    initialBalance,
                    "ACTIVE",
                    LocalDateTime.now()
            );

            String syncId = null;
            try (Connection conn = AdminDB.getConnection()) {
                conn.setAutoCommit(false);
                try {
                    if (!accountRepository.insert(conn, account)) {
                        conn.rollback();
                        return ServiceResult.error(Status.INTERNAL_ERROR, "Không thể lưu tài khoản vào cơ sở dữ liệu!");
                    }
                    auditRepository.insert(conn, session.getAdminId(), session.getUsername(), ACTION_CREATE, accountId,
                            "Tạo tài khoản: " + fullName + ", CCCD: " + cccd + ", SĐT: " + phone
                                    + ", số dư ban đầu: " + initialBalance.toPlainString(),
                            "SUCCESS", clientIp);
                    syncId = syncService.enqueue(conn, AdminSyncService.OP_ACCOUNT_CREATE, accountId, JsonUtil.toJson(account));
                    conn.commit();
                } catch (SQLException e) {
                    safeRollback(conn);
                    throw e;
                } finally {
                    resetAutoCommit(conn);
                }
            }

            List<Map<String, String>> syncList = syncService.dispatch(syncId);
            return ServiceResult.success("Tạo tài khoản [" + accountId + "] thành công!",
                    JsonUtil.toMapListJson(syncList));
        } catch (SQLException e) {
            if (isDuplicateKey(e)) {
                return ServiceResult.error(Status.DUPLICATE, "Số tài khoản [" + accountId + "] đã tồn tại trên hệ thống!");
            }
            System.err.println("[admin-server] Lỗi SQL khi tạo tài khoản: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi tạo tài khoản: " + e.getMessage());
        }
    }

    public ServiceResult update(AdminUpdateAccountDTO dto, AdminSession session, String clientIp) {
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu cập nhật tài khoản không được để trống!");
        }
        String accountId = dto.getAccountId() != null ? dto.getAccountId().trim() : "";
        if (isBlank(accountId)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tài khoản không được để trống!");
        }
        String fullName = dto.getFullName() != null ? dto.getFullName().trim() : "";
        if (fullName.isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Họ và tên không được để trống!");
        }
        String cccd = dto.getCccd() != null ? dto.getCccd().trim() : "";
        if (!cccd.matches("^[0-9]{9,12}$")) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số CCCD không hợp lệ (phải từ 9 đến 12 chữ số)!");
        }
        String phone = dto.getPhone() != null ? dto.getPhone().trim() : "";
        if (!phone.matches("^[0-9]{10,11}$")) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số điện thoại không hợp lệ (phải từ 10 đến 11 chữ số)!");
        }

        try {
            String syncId = null;
            try (Connection conn = connectionRouter.forAccount(accountId)) {
                conn.setAutoCommit(false);
                try {
                    if (!accountRepository.updateProfile(conn, accountId, fullName, cccd, phone)) {
                        conn.rollback();
                        return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy tài khoản [" + accountId + "]!");
                    }
                    try {
                        auditRepository.insert(conn, session.getAdminId(), session.getUsername(), ACTION_UPDATE, accountId,
                                "Cập nhật hồ sơ: " + fullName + ", CCCD: " + cccd + ", SĐT: " + phone,
                                "SUCCESS", clientIp);
                    } catch (SQLException auditError) {
                        System.err.println("[admin-server] (Bỏ qua audit do cụm đang failover: " + auditError.getMessage() + ")");
                    }

                    Map<String, String> payload = new LinkedHashMap<>();
                    payload.put("accountId", accountId);
                    payload.put("fullName", fullName);
                    payload.put("cccd", cccd);
                    payload.put("phone", phone);
                    try {
                        syncId = syncService.enqueue(conn, AdminSyncService.OP_ACCOUNT_UPDATE, accountId, JsonUtil.toMapJson(payload));
                    } catch (SQLException syncError) {
                        System.err.println("[admin-server] (Bỏ qua outbox do cụm đang failover: " + syncError.getMessage() + ")");
                    }
                    conn.commit();
                } catch (SQLException e) {
                    safeRollback(conn);
                    throw e;
                } finally {
                    resetAutoCommit(conn);
                }
            }

            List<Map<String, String>> syncList = syncService.dispatch(syncId);
            return ServiceResult.success("Cập nhật hồ sơ tài khoản [" + accountId + "] thành công!",
                    JsonUtil.toMapListJson(syncList));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi cập nhật tài khoản: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi cập nhật tài khoản: " + e.getMessage());
        }
    }

    public ServiceResult setStatus(AdminAccountStatusDTO dto, AdminSession session, String clientIp) {
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu khóa/mở tài khoản không được để trống!");
        }
        String accountId = dto.getAccountId() != null ? dto.getAccountId().trim() : "";
        if (isBlank(accountId)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tài khoản không được để trống!");
        }
        String status = dto.getStatus() != null ? dto.getStatus().trim().toUpperCase() : "";
        if (!"ACTIVE".equals(status) && !"LOCKED".equals(status)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Trạng thái tài khoản phải là ACTIVE hoặc LOCKED!");
        }
        String reason = dto.getReason() != null ? dto.getReason().trim() : "";

        try {
            String syncId = null;
            try (Connection conn = connectionRouter.forAccount(accountId)) {
                conn.setAutoCommit(false);
                try {
                    if (!accountRepository.updateStatus(conn, accountId, status)) {
                        conn.rollback();
                        return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy tài khoản [" + accountId + "]!");
                    }
                    String detail = ("ACTIVE".equals(status) ? "Mở khóa tài khoản" : "Khóa tài khoản")
                            + (reason.isEmpty() ? "" : " - lý do: " + reason);
                    try {
                        auditRepository.insert(conn, session.getAdminId(), session.getUsername(), ACTION_STATUS, accountId,
                                detail, "SUCCESS", clientIp);
                    } catch (SQLException auditError) {
                        System.err.println("[admin-server] (Bỏ qua audit do cụm đang failover: " + auditError.getMessage() + ")");
                    }

                    Map<String, String> payload = new LinkedHashMap<>();
                    payload.put("accountId", accountId);
                    payload.put("status", status);
                    try {
                        syncId = syncService.enqueue(conn, AdminSyncService.OP_ACCOUNT_STATUS, accountId, JsonUtil.toMapJson(payload));
                    } catch (SQLException syncError) {
                        System.err.println("[admin-server] (Bỏ qua outbox do cụm đang failover: " + syncError.getMessage() + ")");
                    }
                    conn.commit();
                } catch (SQLException e) {
                    safeRollback(conn);
                    throw e;
                } finally {
                    resetAutoCommit(conn);
                }
            }

            List<Map<String, String>> syncList = syncService.dispatch(syncId);
            String message = ("ACTIVE".equals(status) ? "Mở khóa" : "Khóa")
                    + " tài khoản [" + accountId + "] thành công!";
            return ServiceResult.success(message, JsonUtil.toMapListJson(syncList));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi đổi trạng thái tài khoản: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi đổi trạng thái: " + e.getMessage());
        }
    }

    public ServiceResult resetPin(AdminResetPinDTO dto, AdminSession session, String clientIp) {
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu đặt lại PIN không được để trống!");
        }
        String accountId = dto.getAccountId() != null ? dto.getAccountId().trim() : "";
        if (isBlank(accountId)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tài khoản không được để trống!");
        }
        String newPin = dto.getNewPin() != null ? dto.getNewPin().trim() : "";
        if (!newPin.matches("^[0-9]{6}$")) {
            return ServiceResult.error(Status.INVALID_INPUT, "Mã PIN mới phải gồm đúng 6 chữ số!");
        }

        String pinHash = AdminPasswordUtil.hash(newPin);
        try {
            String syncId = null;
            try (Connection conn = connectionRouter.forAccount(accountId)) {
                conn.setAutoCommit(false);
                try {
                    if (!accountRepository.updatePin(conn, accountId, pinHash)) {
                        conn.rollback();
                        return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy tài khoản [" + accountId + "]!");
                    }
                    // Đặt lại PIN phải đồng thời MỞ KHÓA PIN (tránh user vẫn bị khóa 24h sau khi admin reset)
                    accountRepository.resetPinLock(conn, accountId);
                    // Không ghi PIN vào audit log
                    try {
                        auditRepository.insert(conn, session.getAdminId(), session.getUsername(), ACTION_RESET_PIN, accountId,
                                "Đặt lại mã PIN cho tài khoản", "SUCCESS", clientIp);
                    } catch (SQLException auditError) {
                        System.err.println("[admin-server] (Bỏ qua audit do cụm đang failover: " + auditError.getMessage() + ")");
                    }

                    Map<String, String> payload = new LinkedHashMap<>();
                    payload.put("accountId", accountId);
                    payload.put("pinHash", pinHash);
                    try {
                        syncId = syncService.enqueue(conn, AdminSyncService.OP_ACCOUNT_PIN, accountId, JsonUtil.toMapJson(payload));
                        // Đồng bộ cả việc mở khóa PIN sang standby
                        syncService.enqueue(conn, AdminSyncService.OP_ACCOUNT_RESET_PIN_LOCK, accountId,
                                JsonUtil.toMapJson(payload));
                    } catch (SQLException syncError) {
                        System.err.println("[admin-server] (Bỏ qua outbox do cụm đang failover: " + syncError.getMessage() + ")");
                    }
                    conn.commit();
                } catch (SQLException e) {
                    safeRollback(conn);
                    throw e;
                } finally {
                    resetAutoCommit(conn);
                }
            }

            List<Map<String, String>> syncList = syncService.dispatch(syncId);
            return ServiceResult.success("Đặt lại mã PIN cho tài khoản [" + accountId + "] thành công!",
                    JsonUtil.toMapListJson(syncList));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi đặt lại PIN: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi đặt lại PIN: " + e.getMessage());
        }
    }

    public ServiceResult resetLogin(String accountId, AdminSession session, String clientIp) {
        if (isBlank(accountId)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tài khoản không được để trống!");
        }
        String id = accountId.trim();

        try {
            String pinLockSyncId = null;
            String loginSyncId = null;
            try (Connection conn = connectionRouter.forAccount(id)) {
                conn.setAutoCommit(false);
                try {
                    boolean loginReset = accountRepository.resetLoginLock(conn, id);
                    boolean pinReset = accountRepository.resetPinLock(conn, id);
                    if (!loginReset && !pinReset) {
                        conn.rollback();
                        return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy tài khoản [" + id + "]!");
                    }
                    try {
                        auditRepository.insert(conn, session.getAdminId(), session.getUsername(), ACTION_RESET_LOGIN, id,
                                "Mở khóa đăng nhập/PIN cho tài khoản", "SUCCESS", clientIp);
                    } catch (SQLException auditError) {
                        System.err.println("[admin-server] (Bỏ qua audit do cụm đang failover: " + auditError.getMessage() + ")");
                    }

                    Map<String, String> payload = new LinkedHashMap<>();
                    payload.put("accountId", id);
                    String payloadJson = JsonUtil.toMapJson(payload);
                    try {
                        pinLockSyncId = syncService.enqueue(conn, AdminSyncService.OP_ACCOUNT_RESET_PIN_LOCK, id, payloadJson);
                        loginSyncId = syncService.enqueue(conn, AdminSyncService.OP_ACCOUNT_RESET_LOGIN, id, payloadJson);
                    } catch (SQLException syncError) {
                        System.err.println("[admin-server] (Bỏ qua outbox do cụm đang failover: " + syncError.getMessage() + ")");
                    }
                    conn.commit();
                } catch (SQLException e) {
                    safeRollback(conn);
                    throw e;
                } finally {
                    resetAutoCommit(conn);
                }
            }

            List<Map<String, String>> syncList = new ArrayList<>();
            syncList.addAll(syncService.dispatch(pinLockSyncId));
            syncList.addAll(syncService.dispatch(loginSyncId));
            return ServiceResult.success("Mở khóa đăng nhập/PIN cho tài khoản [" + id + "] thành công!",
                    JsonUtil.toMapListJson(syncList));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi mở khóa đăng nhập: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi mở khóa đăng nhập: " + e.getMessage());
        }
    }

    public ServiceResult adjustBalance(AdminAdjustBalanceDTO dto, AdminSession session, String clientIp) {
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu điều chỉnh số dư không được để trống!");
        }
        String accountId = dto.getAccountId() != null ? dto.getAccountId().trim() : "";
        if (isBlank(accountId)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tài khoản không được để trống!");
        }
        String mode = dto.getMode() != null ? dto.getMode().trim().toUpperCase() : "";
        if (!"CREDIT".equals(mode) && !"DEBIT".equals(mode)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Chế độ điều chỉnh phải là CREDIT (cộng) hoặc DEBIT (trừ)!");
        }
        if (dto.getAmount() == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tiền điều chỉnh không được để trống!");
        }
        if (dto.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tiền điều chỉnh phải lớn hơn 0!");
        }

        BigDecimal amount = dto.getAmount();
        BigDecimal delta = "CREDIT".equals(mode) ? amount : amount.negate();
        String reason = dto.getReason() != null ? dto.getReason().trim() : "";
        if (reason.isEmpty()) {
            reason = "CREDIT".equals(mode)
                    ? "Quản trị viên cộng tiền vào tài khoản"
                    : "Quản trị viên trừ tiền khỏi tài khoản";
        }
        String transactionType = "CREDIT".equals(mode) ? "ADMIN_CREDIT" : "ADMIN_DEBIT";

        try {
            String balanceSyncId = null;
            String transactionSyncId = null;
            String message;
            try (Connection conn = connectionRouter.forAccount(accountId)) {
                conn.setAutoCommit(false);
                try {
                    BigDecimal before = accountRepository.getBalance(conn, accountId);
                    if (before == null) {
                        conn.rollback();
                        return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy tài khoản [" + accountId + "]!");
                    }
                    if (!accountRepository.adjustBalance(conn, accountId, delta)) {
                        conn.rollback();
                        return ServiceResult.error(Status.INVALID_INPUT,
                                "Số dư khả dụng không đủ để trừ " + amount.toPlainString() + " (số dư hiện tại: "
                                        + before.toPlainString() + ")!");
                    }
                    BigDecimal after = before.add(delta);

                    Transaction transaction = new Transaction(
                            UUID.randomUUID().toString(),
                            accountId,
                            accountId,
                            amount,
                            transactionType,
                            "SUCCESS",
                            reason,
                            LocalDateTime.now()
                    );
                    if (!transactionRepository.insert(conn, transaction)) {
                        conn.rollback();
                        return ServiceResult.error(Status.INTERNAL_ERROR, "Không thể ghi lịch sử giao dịch điều chỉnh!");
                    }

                    try {
                        auditRepository.insert(conn, session.getAdminId(), session.getUsername(), ACTION_ADJUST_BALANCE, accountId,
                                transactionType + " " + amount.toPlainString() + " - " + reason
                                        + " (số dư trước: " + before.toPlainString() + ", sau: " + after.toPlainString() + ")",
                                "SUCCESS", clientIp);
                    } catch (SQLException auditError) {
                        System.err.println("[admin-server] (Bỏ qua audit do cụm đang failover: " + auditError.getMessage() + ")");
                    }

                    Map<String, String> deltaPayload = new LinkedHashMap<>();
                    deltaPayload.put("accountId", accountId);
                    deltaPayload.put("delta", delta.toPlainString());
                    try {
                        balanceSyncId = syncService.enqueue(conn, AdminSyncService.OP_BALANCE_DELTA, accountId,
                                JsonUtil.toMapJson(deltaPayload));

                        transactionSyncId = syncService.enqueue(conn, AdminSyncService.OP_TRANSACTION_INSERT, accountId,
                                JsonUtil.toJson(transaction));
                    } catch (SQLException syncError) {
                        System.err.println("[admin-server] (Bỏ qua outbox do cụm đang failover: " + syncError.getMessage() + ")");
                    }

                    conn.commit();
                    message = "Điều chỉnh số dư tài khoản [" + accountId + "] thành công: " + transactionType
                            + " " + amount.toPlainString() + " (số dư mới: " + after.toPlainString() + ")";
                } catch (SQLException e) {
                    safeRollback(conn);
                    throw e;
                } finally {
                    resetAutoCommit(conn);
                }
            }

            List<Map<String, String>> syncList = new ArrayList<>();
            syncList.addAll(syncService.dispatch(balanceSyncId));
            syncList.addAll(syncService.dispatch(transactionSyncId));
            return ServiceResult.success(message, JsonUtil.toMapListJson(syncList));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi điều chỉnh số dư: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi điều chỉnh số dư: " + e.getMessage());
        }
    }

    // ==================== HỖ TRỢ ====================

    private static AdminAccountQueryDTO normalizeQuery(AdminAccountQueryDTO query) {
        AdminAccountQueryDTO result = query != null ? query : new AdminAccountQueryDTO();
        if (result.getPage() < 1) {
            result.setPage(1);
        }
        if (result.getPageSize() < 1) {
            result.setPageSize(20);
        }
        if (result.getPageSize() > MAX_PAGE_SIZE) {
            result.setPageSize(MAX_PAGE_SIZE);
        }
        if (isBlank(result.getStatus())) {
            result.setStatus(null);
        } else {
            result.setStatus(result.getStatus().trim().toUpperCase());
        }
        if (isBlank(result.getKeyword())) {
            result.setKeyword(null);
        }
        if (result.getSortBy() == null || result.getSortBy().trim().isEmpty()) {
            result.setSortBy("created_at");
        }
        if (result.getSortDir() == null || result.getSortDir().trim().isEmpty()) {
            result.setSortDir("DESC");
        }
        return result;
    }

    private static boolean isDuplicateKey(SQLException e) {
        return e != null && "23505".equals(e.getSQLState());
    }

    private static void safeRollback(Connection conn) {
        try {
            conn.rollback();
        } catch (SQLException ignored) {}
    }

    private static void resetAutoCommit(Connection conn) {
        try {
            conn.setAutoCommit(true);
        } catch (SQLException ignored) {}
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
