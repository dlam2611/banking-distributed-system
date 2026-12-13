package service;

import dto.TransferDTO;
import model.Account;
import model.Transaction;
import protocol.Status;
import repository.AccountRepository;
import repository.FailoverManager;
import repository.PendingTransfer;
import repository.PendingTransferRepository;
import repository.TransactionRepository;
import util.JsonUtil;
import util.PasswordUtil;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Chuyển tiền LIÊN CỤM khi một cụm đang failover (dữ liệu 1 bên nằm trên standby).
 *
 * Không thể dùng 1 transaction ACID giữa Citus và standby, nên dùng cơ chế BÙ TRỪ (Saga):
 *   1. Ghi pending_transfer (coordinator local) — bền vững trước khi động vào tiền.
 *   2. DEBIT người gửi trên side của họ (idempotent theo transferId).
 *   3. CREDIT người nhận trên side của họ (idempotent theo transferId).
 *   4. FINALIZE: cập nhật transaction SUCCESS + pending DONE.
 * Nếu bước 3 lỗi vĩnh viễn -> REFUND người gửi.
 * Nếu lỗi tạm thời (DB/mạng) -> giữ trạng thái, daemon sẽ hoàn tất hoặc hoàn tiền sau.
 */
public class CrossClusterTransferService {

    private final AccountRepository accountRepository = new AccountRepository();
    private final TransactionRepository transactionRepository = new TransactionRepository();
    private final PendingTransferRepository pendingRepository = new PendingTransferRepository();
    private final FailoverManager failoverManager = FailoverManager.getInstance();

    /** Lỗi nghiệp vụ khi trừ tiền (số dư không đủ). */
    private static class InsufficientFundsException extends Exception {
    }

    // ------------------------------------------------------------------ entry point
    public ServiceResult transfer(String requestId, String fromAccount, TransferDTO dto) {
        ServiceResult invalid = validate(fromAccount, dto);
        if (invalid != null) {
            return invalid;
        }

        String finalRequestId = (requestId == null || requestId.trim().isEmpty())
                ? UUID.randomUUID().toString() : requestId.trim();
        String transferId = finalRequestId;

        try {
            PendingTransfer existing = pendingRepository.find(transferId);
            if (existing != null) {
                if (PendingTransfer.STATUS_DONE.equals(existing.getStatus())) {
                    return ServiceResult.success("Giao dịch đã được ghi nhận thành công trước đó!",
                            JsonUtil.toJson(buildTransaction(existing)));
                }
                if (PendingTransfer.STATUS_REFUNDED.equals(existing.getStatus())
                        || PendingTransfer.STATUS_FAILED.equals(existing.getStatus())) {
                    return ServiceResult.error(Status.FAILED,
                            "Giao dịch trước đó không thành công (đã hoàn tiền nếu có trừ). Vui lòng thử lại!");
                }
                return execute(existing);
            }

            PendingTransfer pending = new PendingTransfer(
                    transferId,
                    finalRequestId,
                    fromAccount.trim(),
                    dto.getToAccount().trim(),
                    dto.getAmount(),
                    dto.getDescription(),
                    PendingTransfer.STATUS_INIT
            );
            if (!pendingRepository.create(pending)) {
                return ServiceResult.error(Status.INTERNAL_ERROR, "Không thể khởi tạo giao dịch liên cụm!");
            }
            return execute(pendingRepository.find(transferId));
        } catch (SQLException e) {
            System.err.println("[CrossTransfer] Lỗi khởi tạo giao dịch liên cụm: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi chuyển tiền liên cụm: " + e.getMessage());
        }
    }

    /** Daemon gọi để hoàn tất / hoàn tiền các giao dịch treo. */
    public void resume(PendingTransfer pending) {
        try {
            if (PendingTransfer.STATUS_INIT.equals(pending.getStatus())
                    || PendingTransfer.STATUS_DEBITED.equals(pending.getStatus())) {
                // Quá nhiều lần thử -> hoàn tiền để tránh treo tiền vô hạn
                if (pending.getAttempts() >= 12) {
                    refund(pending);
                    return;
                }
                ServiceResult result = execute(pending);
                if (result.isSuccess()) {
                    System.out.println("[CrossTransfer] -> ĐÃ HOÀN TẤT giao dịch liên cụm treo " + pending.getTransferId() + ".");
                }
            } else if (PendingTransfer.STATUS_REFUNDING.equals(pending.getStatus())) {
                refund(pending);
            }
        } catch (Throwable t) {
            pendingRepository.increaseAttempts(pending.getTransferId(), t.getMessage());
            System.err.println("[CrossTransfer] (Daemon chưa xử lý được " + pending.getTransferId() + ": " + t.getMessage() + ")");
        }
    }

    // ------------------------------------------------------------------ thực thi các bước
    private ServiceResult execute(PendingTransfer pending) {
        try {
            // BƯỚC 1: DEBIT người gửi
            if (!isStepApplied(pending, "DEBIT")) {
                debitStep(pending);
            }
            pendingRepository.updateStatus(pending.getTransferId(), PendingTransfer.STATUS_DEBITED, null);

            // BƯỚC 2: CREDIT người nhận
            if (!isStepApplied(pending, "CREDIT")) {
                creditStep(pending);
            }

            // BƯỚC 3: FINALIZE
            finalizeStep(pending);
            pendingRepository.updateStatus(pending.getTransferId(), PendingTransfer.STATUS_DONE, null);
            // Đồng bộ giao dịch sang các standby còn sống để lịch sử bên standby cũng có dữ liệu
            replicateToStandbys(pending);

            return ServiceResult.success(
                    "Chuyển thành công " + pending.getAmount().toPlainString()
                            + " VNĐ đến tài khoản " + pending.getToAccount() + "!",
                    JsonUtil.toJson(buildTransaction(pending)));

        } catch (InsufficientFundsException e) {
            pendingRepository.updateStatus(pending.getTransferId(), PendingTransfer.STATUS_FAILED, "Số dư không đủ");
            return ServiceResult.error(Status.INSUFFICIENT_FUNDS, "Số dư tài khoản không đủ để thực hiện giao dịch!");
        } catch (SQLException e) {
            // Lỗi tạm thời (DB/mạng): giữ trạng thái để daemon xử lý tiếp
            pendingRepository.increaseAttempts(pending.getTransferId(), e.getMessage());
            System.err.println("[CrossTransfer] (Giao dịch " + pending.getTransferId()
                    + " đang chờ xử lý tiếp: " + e.getMessage() + ")");
            return ServiceResult.error(Status.SERVER_UNAVAILABLE,
                    "Giao dịch đang được xử lý do một vùng dữ liệu tạm thời gián đoạn. Vui lòng kiểm tra lại lịch sử sau ít phút.");
        }
    }

    private void debitStep(PendingTransfer pending) throws SQLException, InsufficientFundsException {
        try (Connection conn = failoverManager.getConnection(pending.getFromAccount())) {
            conn.setAutoCommit(false);
            try {
                if (!pendingRepository.claimStep(conn, pending.getTransferId(), "DEBIT")) {
                    conn.rollback();
                    return; // đã áp dụng trước đó
                }
                accountRepository.lockAccountForUpdate(conn, pending.getFromAccount());
                int rows = accountRepository.debit(conn, pending.getFromAccount(), pending.getAmount());
                if (rows == 0) {
                    conn.rollback();
                    throw new InsufficientFundsException();
                }
                Transaction tx = buildTransaction(pending);
                tx.setStatus("PENDING");
                if (!transactionRepository.save(conn, tx)) {
                    conn.rollback();
                    throw new SQLException("Không ghi được lịch sử giao dịch");
                }
                conn.commit();
                // Đồng bộ số dư sang standby của cụm người gửi (nếu cụm đó đang khỏe)
                replicateDelta(pending.getFromAccount(), pending.getAmount(), false);
            } catch (SQLException | InsufficientFundsException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        }
    }

    private void creditStep(PendingTransfer pending) throws SQLException {
        try (Connection conn = failoverManager.getConnection(pending.getToAccount())) {
            conn.setAutoCommit(false);
            try {
                if (!pendingRepository.claimStep(conn, pending.getTransferId(), "CREDIT")) {
                    conn.rollback();
                    return; // đã áp dụng trước đó
                }
                int rows = accountRepository.credit(conn, pending.getToAccount(), pending.getAmount());
                if (rows == 0) {
                    conn.rollback();
                    throw new SQLException("Không cộng được tiền cho tài khoản nhận");
                }
                conn.commit();
                // Đồng bộ số dư sang standby của cụm người nhận (nếu cụm đó đang khỏe)
                replicateDelta(pending.getToAccount(), pending.getAmount(), true);
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        }
    }

    private void finalizeStep(PendingTransfer pending) {
        try (Connection conn = failoverManager.getConnection(pending.getFromAccount())) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE transactions SET status = 'SUCCESS' WHERE transaction_id = ? AND from_account = ?")) {
                ps.setString(1, pending.getTransferId());
                ps.setString(2, pending.getFromAccount());
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            // Không chặn kết quả: daemon sẽ thử lại (status DEBITED -> credit đã applied -> finalize)
            System.err.println("[CrossTransfer] (Chưa cập nhật được trạng thái SUCCESS cho "
                    + pending.getTransferId() + ": " + e.getMessage() + ")");
        }
    }

    private void refund(PendingTransfer pending) {
        pendingRepository.updateStatus(pending.getTransferId(), PendingTransfer.STATUS_REFUNDING, "Đang hoàn tiền");
        try (Connection conn = failoverManager.getConnection(pending.getFromAccount())) {
            conn.setAutoCommit(false);
            try {
                if (pendingRepository.claimStep(conn, pending.getTransferId(), "REFUND")) {
                    accountRepository.credit(conn, pending.getFromAccount(), pending.getAmount());
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE transactions SET status = 'REFUNDED' WHERE transaction_id = ? AND from_account = ?")) {
                        ps.setString(1, pending.getTransferId());
                        ps.setString(2, pending.getFromAccount());
                        ps.executeUpdate();
                    }
                }
                conn.commit();
                pendingRepository.updateStatus(pending.getTransferId(), PendingTransfer.STATUS_REFUNDED, "Đã hoàn tiền");
                System.out.println("[CrossTransfer] -> ĐÃ HOÀN TIỀN cho giao dịch treo " + pending.getTransferId() + ".");
            } catch (SQLException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                }
                pendingRepository.updateStatus(pending.getTransferId(), PendingTransfer.STATUS_REFUNDING, e.getMessage());
                System.err.println("[CrossTransfer] (Hoàn tiền chưa được, sẽ thử lại: " + e.getMessage() + ")");
            } finally {
                try {
                    conn.setAutoCommit(true);
                } catch (SQLException ignored) {
                }
            }
        } catch (SQLException e) {
            pendingRepository.updateStatus(pending.getTransferId(), PendingTransfer.STATUS_REFUNDING, e.getMessage());
        }
    }

    // ------------------------------------------------------------------ helpers
    /** Đồng bộ delta số dư sang standby (bỏ qua nếu cụm đó đang failover: đã ghi trực tiếp vào standby). */
    private void replicateDelta(String accountId, java.math.BigDecimal amount, boolean isCredit) {
        try {
            if (!failoverManager.isFailedOverAccount(accountId)) {
                repository.SyncReplicationRepository.getInstance().replicateUpdateBalance(accountId, amount, isCredit);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Đồng bộ bản ghi giao dịch sang standby của cụm NGƯỜI GỬI (standby phải khớp primary cùng cụm).
     */
    private void replicateToStandbys(PendingTransfer pending) {
        try {
            repository.SyncReplicationRepository.getInstance().replicateTransaction(buildTransaction(pending));
        } catch (Exception ignored) {
        }
    }

    private boolean isStepApplied(PendingTransfer pending, String step) {
        try (Connection conn = failoverManager.getConnection(
                "DEBIT".equals(step) || "REFUND".equals(step) ? pending.getFromAccount() : pending.getToAccount())) {
            return pendingRepository.isStepApplied(conn, pending.getTransferId(), step);
        } catch (SQLException e) {
            return false;
        }
    }

    private Transaction buildTransaction(PendingTransfer pending) {
        return new Transaction(
                pending.getTransferId(),
                pending.getFromAccount(),
                pending.getToAccount(),
                pending.getAmount(),
                "TRANSFER",
                "SUCCESS",
                pending.getDescription(),
                LocalDateTime.now()
        );
    }

    /** Kiểm tra dữ liệu đầu vào + tài khoản + PIN + số dư + hạn mức. Trả null nếu hợp lệ. */
    private ServiceResult validate(String fromAccount, TransferDTO dto) {
        if (fromAccount == null || fromAccount.trim().isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Không xác định được tài khoản người gửi!");
        }
        if (dto == null) {
            return ServiceResult.error(Status.INVALID_INPUT, "Dữ liệu chuyển tiền không được để trống!");
        }
        if (dto.getToAccount() == null || dto.getToAccount().trim().isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Vui lòng nhập số tài khoản người nhận!");
        }
        String from = fromAccount.trim();
        String to = dto.getToAccount().trim();
        if (from.equals(to)) {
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

        try {
            Account sender = accountRepository.findById(from);
            if (sender == null) {
                return ServiceResult.error(Status.NOT_FOUND, "Tài khoản người gửi không tồn tại trên hệ thống!");
            }
            if (!"ACTIVE".equalsIgnoreCase(sender.getStatus())) {
                return ServiceResult.error(Status.FORBIDDEN, "Tài khoản của bạn đang bị khóa hoặc ngưng hoạt động!");
            }
            if (sender.getPinLockedUntil() != null && sender.getPinLockedUntil().isAfter(LocalDateTime.now())) {
                return ServiceResult.error(Status.FORBIDDEN,
                        "Tính năng chuyển tiền của bạn đang bị khóa do nhập sai mã PIN quá 5 lần. Vui lòng thử lại sau!");
            }
            if (!PasswordUtil.checkPassword(dto.getPin().trim(), sender.getPin())) {
                int failed = sender.getFailedPinAttempts() + 1;
                accountRepository.incrementFailedPin(from);
                if (failed >= 5) {
                    accountRepository.lockPin(from, LocalDateTime.now().plusHours(24));
                    return ServiceResult.error(Status.FORBIDDEN,
                            "Bạn đã nhập sai mã PIN 5 lần! Tính năng giao dịch bị khóa trong 24 giờ.");
                }
                return ServiceResult.error(Status.UNAUTHORIZED,
                        "Mã PIN xác thực giao dịch không chính xác! Bạn còn " + (5 - failed) + " lần thử.");
            }
            accountRepository.resetFailedPin(from);

            if (sender.getBalance() == null || sender.getBalance().compareTo(amount) < 0) {
                return ServiceResult.error(Status.INSUFFICIENT_FUNDS,
                        "Số dư tài khoản không đủ để thực hiện giao dịch (Số dư hiện tại: "
                                + (sender.getBalance() != null ? sender.getBalance().toPlainString() : "0") + " VNĐ)!");
            }

            Account receiver = accountRepository.findById(to);
            if (receiver == null) {
                return ServiceResult.error(Status.NOT_FOUND, "Số tài khoản người nhận [" + to + "] không tồn tại!");
            }
            if (!"ACTIVE".equalsIgnoreCase(receiver.getStatus())) {
                return ServiceResult.error(Status.FORBIDDEN, "Tài khoản người nhận đang bị khóa, không thể nhận tiền!");
            }

            BigDecimal todayOutgoing = transactionRepository.sumTodayOutgoing(from);
            BigDecimal dailyLimit = new BigDecimal("500000000");
            if (todayOutgoing.add(amount).compareTo(dailyLimit) > 0) {
                return ServiceResult.error(Status.INVALID_INPUT,
                        "Vượt hạn mức chuyển tiền " + dailyLimit.toPlainString()
                                + " VNĐ/ngày (hôm nay đã chuyển " + todayOutgoing.toPlainString() + " VNĐ)!");
            }
            return null;
        } catch (SQLException e) {
            System.err.println("[CrossTransfer] Lỗi kiểm tra dữ liệu: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi kết nối cơ sở dữ liệu: " + e.getMessage());
        }
    }
}
