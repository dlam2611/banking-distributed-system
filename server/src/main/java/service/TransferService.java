package service;

import dto.TransferDTO;
import model.Account;
import model.Transaction;
import protocol.Status;
import repository.AccountRepository;
import repository.DBConnection;
import repository.TransactionRepository;
import util.JsonUtil;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.UUID;

public class TransferService {

    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;
    private final CrossClusterTransferService crossClusterTransferService = new CrossClusterTransferService();

    public TransferService() {
        this.accountRepository = new AccountRepository();
        this.transactionRepository = new TransactionRepository();
    }

    public TransferService(AccountRepository accountRepository,
                           TransactionRepository transactionRepository) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
    }

    public ServiceResult transfer(String fromAccount, TransferDTO dto) {
        return transfer(UUID.randomUUID().toString(), fromAccount, dto);
    }

    public ServiceResult transfer(String requestId, String fromAccount, TransferDTO dto) {
        if (requestId == null || requestId.trim().isEmpty()) {
            requestId = UUID.randomUUID().toString();
        }
        requestId = requestId.trim();

        if (fromAccount == null || fromAccount.trim().isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Không xác định được tài khoản người gửi!");
        }
        fromAccount = fromAccount.trim();

        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu chuyển tiền không được để trống!");
        }

        if (dto.getToAccount() == null || dto.getToAccount().trim().isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Vui lòng nhập số tài khoản người nhận!");
        }
        String toAccount = dto.getToAccount().trim();

        if (fromAccount.equals(toAccount)) {
            return ServiceResult.error(Status.INVALID_INPUT, "Không thể chuyển tiền cho chính tài khoản của bạn!");
        }

        BigDecimal amount = dto.getAmount();
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tiền chuyển phải lớn hơn 0!");
        }

        if (amount.scale() > 2) {
            return ServiceResult.error(Status.INVALID_INPUT, "Số tiền chuyển không được vượt quá 2 chữ số thập phân!");
        }

        if (dto.getPin() == null || dto.getPin().trim().isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Vui lòng nhập mã PIN giao dịch để xác thực!");
        }
        String inputPin = dto.getPin().trim();

        // Chuyển tiền LIÊN CỤM khi một cụm đang failover: không thể ACID giữa Citus và standby
        // -> dùng cơ chế bù trừ (debit -> credit -> refund nếu lỗi, có daemon xử lý tiếp).
        if (repository.FailoverManager.getInstance().isCrossClusterWithFailover(fromAccount, dto.getToAccount())) {
            return crossClusterTransferService.transfer(requestId, fromAccount, dto);
        }

        try {
            Account sender = accountRepository.findById(fromAccount);
            if (sender == null) {
                return ServiceResult.error(Status.NOT_FOUND, "Tài khoản người gửi không tồn tại trên hệ thống!");
            }
            if (!"ACTIVE".equalsIgnoreCase(sender.getStatus())) {
                return ServiceResult.error(Status.FORBIDDEN, "Tài khoản của bạn đang bị khóa hoặc ngưng hoạt động!");
            }

            // Kiểm tra chống brute-force mã PIN (Lỗi 14)
            if (sender.getPinLockedUntil() != null && sender.getPinLockedUntil().isAfter(LocalDateTime.now())) {
                return ServiceResult.error(Status.FORBIDDEN, "Tính năng chuyển tiền của bạn đang bị khóa do nhập sai mã PIN quá 5 lần. Vui lòng thử lại sau!");
            }

            // So khớp mã PIN an toàn qua BCrypt hash (Lỗi 12)
            boolean pinValid = util.PasswordUtil.checkPassword(inputPin, sender.getPin());
            if (!pinValid) {
                int failed = sender.getFailedPinAttempts() + 1;
                accountRepository.incrementFailedPin(fromAccount);
                if (failed >= 5) {
                    accountRepository.lockPin(fromAccount, LocalDateTime.now().plusHours(24));
                    return ServiceResult.error(Status.FORBIDDEN, "Bạn đã nhập sai mã PIN 5 lần! Tính năng giao dịch bị khóa trong 24 giờ.");
                }
                return ServiceResult.error(Status.UNAUTHORIZED, "Mã PIN xác thực giao dịch không chính xác! Bạn còn " + (5 - failed) + " lần thử.");
            }

            // Nhập đúng PIN -> Reset số lần nhập sai
            accountRepository.resetFailedPin(fromAccount);

            if (sender.getBalance() == null || sender.getBalance().compareTo(amount) < 0) {
                return ServiceResult.error(Status.INSUFFICIENT_FUNDS,
                        "Số dư tài khoản không đủ để thực hiện giao dịch (Số dư hiện tại: " +
                        (sender.getBalance() != null ? sender.getBalance().toPlainString() : "0") + " VNĐ)!");
            }

            Account receiver = accountRepository.findById(toAccount);
            if (receiver == null) {
                return ServiceResult.error(Status.NOT_FOUND, "Số tài khoản người nhận [" + toAccount + "] không tồn tại!");
            }
            if (!"ACTIVE".equalsIgnoreCase(receiver.getStatus())) {
                return ServiceResult.error(Status.FORBIDDEN, "Tài khoản người nhận đang bị khóa, không thể nhận tiền!");
            }

            // Hạn mức chuyển tiền theo ngày (500.000.000 VNĐ/ngày/tài khoản)
            BigDecimal todayOutgoing = transactionRepository.sumTodayOutgoing(fromAccount);
            BigDecimal dailyLimit = new BigDecimal("500000000");
            if (todayOutgoing.add(amount).compareTo(dailyLimit) > 0) {
                return ServiceResult.error(Status.INVALID_INPUT,
                        "Vượt hạn mức chuyển tiền " + dailyLimit.toPlainString()
                                + " VNĐ/ngày (hôm nay đã chuyển " + todayOutgoing.toPlainString() + " VNĐ)!");
            }

        } catch (SQLException e) {
            System.err.println("Lỗi kiểm tra dữ liệu trước khi chuyển tiền: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi kết nối cơ sở dữ liệu: " + e.getMessage());
        }

        Connection conn = null;
        try {
            // Failover: nếu cụm của một trong hai tài khoản đang lỗi primary -> dùng standby;
            // nếu hai tài khoản khác cụm và một cụm lỗi -> không thể atomic => từ chối rõ ràng.
            conn = repository.FailoverManager.getInstance().getConnectionForTransfer(fromAccount, toAccount);
            if (conn == null) {
                return ServiceResult.error(Status.SERVER_UNAVAILABLE,
                        "Vùng dữ liệu của một trong hai tài khoản đang tạm thời không khả dụng (primary đang lỗi). "
                                + "Vui lòng thử lại sau!");
            }
            String idemTable = repository.FailoverManager.getInstance().idempotencyTable(fromAccount);
            conn.setAutoCommit(false);

            // =====================================================================
            // BƯỚC 1: KIỂM TRA IDEMPOTENCY KEY CHỐNG TRỪ TIỀN 2 LẦN KHI RETRY (Lỗi 17)
            // =====================================================================
            String checkKeySql = "SELECT status, response_payload FROM " + idemTable + " WHERE request_id = ? AND account_id = ? FOR UPDATE";
            try (PreparedStatement psCheck = conn.prepareStatement(checkKeySql)) {
                psCheck.setString(1, requestId);
                psCheck.setString(2, fromAccount);
                try (ResultSet rs = psCheck.executeQuery()) {
                    if (rs.next()) {
                        String prevStatus = rs.getString("status");
                        String prevPayload = rs.getString("response_payload");
                        conn.rollback();
                        if ("SUCCESS".equalsIgnoreCase(prevStatus)) {
                            // Đã xử lý thành công ở lần trước -> Trả lại kết quả cũ ngay lập tức, không trừ tiền lần 2!
                            return ServiceResult.success("Giao dịch đã được ghi nhận thành công trước đó!", prevPayload);
                        } else {
                            return ServiceResult.error(Status.DUPLICATE, "Giao dịch đang được xử lý hoặc đã kết thúc!");
                        }
                    }
                }
            }

            // Ghi nhận requestId ở trạng thái PENDING
            String insertKeySql = "INSERT INTO " + idemTable + " (request_id, account_id, command, status, created_at) VALUES (?, ?, 'TRANSFER', 'PENDING', NOW())";
            try (PreparedStatement psInsert = conn.prepareStatement(insertKeySql)) {
                psInsert.setString(1, requestId);
                psInsert.setString(2, fromAccount);
                psInsert.executeUpdate();
            }

            // =====================================================================
            // BƯỚC 2: KHÓA BẢN GHI DB THEO THỨ TỰ TỪ ĐIỂN CHỐNG DEADLOCK & RACE CONDITION (Lỗi 16 & 18)
            // =====================================================================
            String firstAcc = fromAccount.compareTo(toAccount) < 0 ? fromAccount : toAccount;
            String secondAcc = fromAccount.compareTo(toAccount) < 0 ? toAccount : fromAccount;

            accountRepository.lockAccountForUpdate(conn, firstAcc);
            if (!firstAcc.equals(secondAcc)) {
                accountRepository.lockAccountForUpdate(conn, secondAcc);
            }

            // =====================================================================
            // BƯỚC 3: THỰC THI TRỪ TIỀN VÀ CỘNG TIỀN TRONG TRANSACTION
            // =====================================================================
            int debitResult = accountRepository.debit(conn, fromAccount, amount);
            if (debitResult == 0) {
                conn.rollback();
                return ServiceResult.error(Status.INSUFFICIENT_FUNDS, "Số dư tài khoản không đủ để thực hiện giao dịch!");
            }

            int creditResult = accountRepository.credit(conn, toAccount, amount);
            if (creditResult == 0) {
                conn.rollback();
                return ServiceResult.error(Status.INTERNAL_ERROR, "Không thể ghi nhận tiền vào tài khoản người nhận!");
            }

            String txId = UUID.randomUUID().toString();
            String description = dto.getDescription() != null && !dto.getDescription().trim().isEmpty()
                    ? dto.getDescription().trim()
                    : "Chuyen tien den " + toAccount;

            Transaction tx = new Transaction(
                    txId,
                    fromAccount,
                    toAccount,
                    amount,
                    "TRANSFER",
                    "SUCCESS",
                    description,
                    LocalDateTime.now()
            );

            boolean txSaved = transactionRepository.save(conn, tx);
            if (!txSaved) {
                conn.rollback();
                return ServiceResult.error(Status.INTERNAL_ERROR, "Không thể ghi nhận lịch sử giao dịch!");
            }

            // =====================================================================
            // BƯỚC 4: CẬP NHẬT IDEMPOTENCY KEY SANG SUCCESS VÀ COMMIT
            // =====================================================================
            String updateKeySql = "UPDATE " + idemTable + " SET status = 'SUCCESS', response_payload = ? WHERE request_id = ? AND account_id = ?";
            try (PreparedStatement psUpd = conn.prepareStatement(updateKeySql)) {
                psUpd.setString(1, JsonUtil.toJson(tx));
                psUpd.setString(2, requestId);
                psUpd.setString(3, fromAccount);
                psUpd.executeUpdate();
            }

            conn.commit();

            // ĐỒNG BỘ DỮ LIỆU SANG STANDBY NODE BẰNG JAVA THUẦN KHI GIAO DỊCH THÀNH CÔNG
            repository.SyncReplicationRepository replication = repository.SyncReplicationRepository.getInstance();
            replication.replicateUpdateBalance(fromAccount, amount, false);
            replication.replicateUpdateBalance(toAccount, amount, true);
            replication.replicateTransaction(tx);

            return ServiceResult.success(
                    "Chuyển thành công " + amount.toPlainString() + " VNĐ đến tài khoản " + toAccount + "!",
                    JsonUtil.toJson(tx)
            );

        } catch (Exception e) {
            System.err.println("Lỗi nghiêm trọng khi thực hiện giao dịch chuyển tiền: " + e.getMessage());
            if (conn != null) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    System.err.println("Không thể rollback giao dịch: " + rollbackEx.getMessage());
                }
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
