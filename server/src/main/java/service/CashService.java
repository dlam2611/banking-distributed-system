package service;

import dto.CashDTO;
import model.Account;
import model.Transaction;
import protocol.Status;
import repository.AccountRepository;
import repository.DBConnection;
import repository.SyncReplicationRepository;
import repository.TransactionRepository;
import util.JsonUtil;
import util.PasswordUtil;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Nghiệp vụ NẠP TIỀN (DEPOSIT) và RÚT TIỀN (WITHDRAW) của khách hàng.
 *
 * Nguyên tắc giống TransferService:
 *  - Xác thực session token ở handler, xác thực mã PIN (BCrypt) + chống brute-force tại đây.
 *  - Chống trùng giao dịch bằng idempotency_keys (requestId).
 *  - Cập nhật số dư + ghi transactions + idempotency trong CÙNG một transaction DB.
 *  - Sau khi commit: đồng bộ số dư + giao dịch sang standby (SyncReplicationRepository).
 */
public class CashService {

    public static final String TYPE_DEPOSIT = "DEPOSIT";
    public static final String TYPE_WITHDRAW = "WITHDRAW";

    /** Hạn mức tối đa cho một giao dịch nạp/rút (VNĐ). */
    private static final BigDecimal MAX_PER_TRANSACTION = new BigDecimal("500000000");

    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;

    public CashService() {
        this(new AccountRepository(), new TransactionRepository());
    }

    public CashService(AccountRepository accountRepository, TransactionRepository transactionRepository) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
    }

    public ServiceResult deposit(String requestId, String accountId, CashDTO dto) {
        return execute(true, requestId, accountId, dto);
    }

    public ServiceResult withdraw(String requestId, String accountId, CashDTO dto) {
        return execute(false, requestId, accountId, dto);
    }

    private ServiceResult execute(boolean isDeposit, String requestId, String accountId, CashDTO dto) {
        String action = isDeposit ? "Nạp" : "Rút";

        // ---------- 1. Validate đầu vào ----------
        if (accountId == null || accountId.trim().isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Không xác định được tài khoản " + action.toLowerCase() + " tiền!");
        }
        final String acc = accountId.trim();

        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu " + action.toLowerCase() + " tiền không được để trống!");
        }
        BigDecimal amount = dto.getAmount();
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tiền " + action.toLowerCase() + " phải lớn hơn 0!");
        }
        if (amount.scale() > 2) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tiền không được vượt quá 2 chữ số thập phân!");
        }
        if (amount.compareTo(MAX_PER_TRANSACTION) > 0) {
            return ServiceResult.error(Status.INVALID_INPUT,
                    "Số tiền vượt hạn mức " + MAX_PER_TRANSACTION.toPlainString() + " VNĐ/giao dịch!");
        }
        if (dto.getPin() == null || !dto.getPin().trim().matches("^[0-9]{6}$")) {
            return ServiceResult.error(Status.INVALID_INPUT, "Mã PIN phải gồm đúng 6 chữ số!");
        }
        final String inputPin = dto.getPin().trim();

        String finalRequestId = (requestId == null || requestId.trim().isEmpty())
                ? UUID.randomUUID().toString() : requestId.trim();

        // ---------- 2. Kiểm tra tài khoản + PIN (chống brute-force) ----------
        try {
            Account account = accountRepository.findById(acc);
            if (account == null) {
                return ServiceResult.error(Status.NOT_FOUND, "Tài khoản [" + acc + "] không tồn tại trên hệ thống!");
            }
            if (!"ACTIVE".equalsIgnoreCase(account.getStatus())) {
                return ServiceResult.error(Status.FORBIDDEN, "Tài khoản của bạn đang bị khóa hoặc ngưng hoạt động!");
            }
            if (account.getPinLockedUntil() != null && account.getPinLockedUntil().isAfter(LocalDateTime.now())) {
                return ServiceResult.error(Status.FORBIDDEN,
                        "Tính năng giao dịch đang bị khóa do nhập sai mã PIN quá 5 lần. Vui lòng thử lại sau!");
            }
            if (!PasswordUtil.checkPassword(inputPin, account.getPin())) {
                int failed = account.getFailedPinAttempts() + 1;
                accountRepository.incrementFailedPin(acc);
                if (failed >= 5) {
                    accountRepository.lockPin(acc, LocalDateTime.now().plusHours(24));
                    return ServiceResult.error(Status.FORBIDDEN,
                            "Bạn đã nhập sai mã PIN 5 lần! Tính năng giao dịch bị khóa trong 24 giờ.");
                }
                return ServiceResult.error(Status.UNAUTHORIZED,
                        "Mã PIN xác thực giao dịch không chính xác! Bạn còn " + (5 - failed) + " lần thử.");
            }
            accountRepository.resetFailedPin(acc);
        } catch (SQLException e) {
            System.err.println("Lỗi kiểm tra tài khoản khi " + action.toLowerCase() + " tiền: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi kết nối cơ sở dữ liệu: " + e.getMessage());
        }

        // Hạn mức rút tiền theo ngày (500.000.000 VNĐ/ngày/tài khoản)
        if (!isDeposit) {
            BigDecimal todayOutgoing = transactionRepository.sumTodayOutgoing(acc);
            BigDecimal dailyLimit = new BigDecimal("500000000");
            if (todayOutgoing.add(amount).compareTo(dailyLimit) > 0) {
                return ServiceResult.error(Status.INVALID_INPUT,
                        "Vượt hạn mức rút tiền " + dailyLimit.toPlainString()
                                + " VNĐ/ngày (hôm nay đã rút " + todayOutgoing.toPlainString() + " VNĐ)!");
            }
        }

        // ---------- 3. Transaction DB: idempotency + cập nhật số dư + ghi lịch sử ----------
        Connection conn = null;
        try {
            // Failover: cụm của tài khoản đang lỗi primary -> ghi trực tiếp vào standby
            conn = repository.FailoverManager.getInstance().getConnection(acc);
            String idemTable = repository.FailoverManager.getInstance().idempotencyTable(acc);
            conn.setAutoCommit(false);

            String checkKeySql = "SELECT status, response_payload FROM " + idemTable + " WHERE request_id = ? AND account_id = ? FOR UPDATE";
            try (PreparedStatement ps = conn.prepareStatement(checkKeySql)) {
                ps.setString(1, finalRequestId);
                ps.setString(2, acc);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        String prevStatus = rs.getString("status");
                        String prevPayload = rs.getString("response_payload");
                        conn.rollback();
                        if ("SUCCESS".equalsIgnoreCase(prevStatus)) {
                            return ServiceResult.success("Giao dịch đã được ghi nhận thành công trước đó!", prevPayload);
                        }
                        return ServiceResult.error(Status.DUPLICATE, "Giao dịch đang được xử lý hoặc đã kết thúc!");
                    }
                }
            }

            String command = isDeposit ? TYPE_DEPOSIT : TYPE_WITHDRAW;
            String insertKeySql = "INSERT INTO " + idemTable + " (request_id, account_id, command, status, created_at) VALUES (?, ?, ?, 'PENDING', NOW())";
            try (PreparedStatement ps = conn.prepareStatement(insertKeySql)) {
                ps.setString(1, finalRequestId);
                ps.setString(2, acc);
                ps.setString(3, command);
                ps.executeUpdate();
            }

            accountRepository.lockAccountForUpdate(conn, acc);

            int affected;
            if (isDeposit) {
                affected = accountRepository.credit(conn, acc, amount);
            } else {
                affected = accountRepository.debit(conn, acc, amount);
            }
            if (affected == 0) {
                conn.rollback();
                if (isDeposit) {
                    return ServiceResult.error(Status.INTERNAL_ERROR, "Không thể cộng tiền vào tài khoản!");
                }
                return ServiceResult.error(Status.INSUFFICIENT_FUNDS, "Số dư tài khoản không đủ để rút tiền!");
            }

            String description = dto.getDescription() != null && !dto.getDescription().trim().isEmpty()
                    ? dto.getDescription().trim()
                    : (isDeposit ? "Nap tien vao tai khoan" : "Rut tien tu tai khoan");

            Transaction tx = new Transaction(
                    UUID.randomUUID().toString(),
                    acc,
                    acc,
                    amount,
                    command,
                    "SUCCESS",
                    description,
                    LocalDateTime.now()
            );

            if (!transactionRepository.save(conn, tx)) {
                conn.rollback();
                return ServiceResult.error(Status.INTERNAL_ERROR, "Không thể ghi nhận lịch sử giao dịch!");
            }

            String updateKeySql = "UPDATE " + idemTable + " SET status = 'SUCCESS', response_payload = ? WHERE request_id = ? AND account_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(updateKeySql)) {
                ps.setString(1, JsonUtil.toJson(tx));
                ps.setString(2, finalRequestId);
                ps.setString(3, acc);
                ps.executeUpdate();
            }

            conn.commit();

            // ---------- 4. Đồng bộ sang standby (sau commit) ----------
            SyncReplicationRepository replication = SyncReplicationRepository.getInstance();
            replication.replicateUpdateBalance(acc, amount, isDeposit);
            replication.replicateTransaction(tx);

            return ServiceResult.success(
                    action + " thành công " + amount.toPlainString() + " VNĐ " +
                            (isDeposit ? "vào" : "từ") + " tài khoản " + acc + "!",
                    JsonUtil.toJson(tx)
            );

        } catch (Exception e) {
            System.err.println("Lỗi nghiêm trọng khi " + action.toLowerCase() + " tiền: " + e.getMessage());
            if (conn != null) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {}
            }
            return ServiceResult.error(Status.INTERNAL_ERROR, "Giao dịch thất bại do lỗi hệ thống: " + e.getMessage());
        } finally {
            if (conn != null) {
                try {
                    conn.setAutoCommit(true);
                    conn.close();
                } catch (SQLException ignored) {}
            }
        }
    }
}
