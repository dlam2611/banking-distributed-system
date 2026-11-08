package service;

import repository.DBConnection;

import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class ReconciliationService {

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Reconciliation-Thread");
        t.setDaemon(true);
        return t;
    });

    public void start() {
        scheduler.scheduleWithFixedDelay(this::reconcilePendingTransactions, 30, 60, TimeUnit.SECONDS);
        System.out.println("[ReconciliationService] Đã kích hoạt tiến trình tự động đối soát giao dịch.");
    }

    private void reconcilePendingTransactions() {
        String queryStuckTx = "SELECT request_id, account_id, created_at FROM idempotency_keys " +
                              "WHERE status = 'PENDING' AND created_at < NOW() - INTERVAL '3 minutes' LIMIT 50";

        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(queryStuckTx);
             ResultSet rs = ps.executeQuery()) {

            while (rs.next()) {
                String reqId = rs.getString("request_id");
                String senderAccount = rs.getString("account_id");
                System.out.println("[Reconciliation] Phát hiện giao dịch bị treo: " + reqId + " của tài khoản: " + senderAccount);
                resolveStuckTransaction(reqId, senderAccount);
            }

        } catch (SQLException e) {
            System.err.println("[Reconciliation] Lỗi khi quét giao dịch treo: " + e.getMessage());
        }
    }

    private void resolveStuckTransaction(String requestId, String senderAccount) {
        Connection conn = null;
        try {
            conn = DBConnection.getConnection();
            conn.setAutoCommit(false);

            String checkTxSql = "SELECT amount, to_account, status FROM transactions WHERE transaction_id = ?";
            BigDecimal amount = null;
            String txStatus = null;

            try (PreparedStatement psTx = conn.prepareStatement(checkTxSql)) {
                psTx.setString(1, requestId);
                try (ResultSet rs = psTx.executeQuery()) {
                    if (rs.next()) {
                        amount = rs.getBigDecimal("amount");
                        txStatus = rs.getString("status");
                    }
                }
            }

            if (!"SUCCESS".equalsIgnoreCase(txStatus) && amount != null) {
                // Hoàn lại tiền cho tài khoản A (Compensating Transaction)
                String refundSql = "UPDATE accounts SET balance = balance + ? WHERE account_id = ?";
                try (PreparedStatement psRefund = conn.prepareStatement(refundSql)) {
                    psRefund.setBigDecimal(1, amount);
                    psRefund.setString(2, senderAccount);
                    psRefund.executeUpdate();
                }

                String logRefundSql = "INSERT INTO transactions (transaction_id, from_account, to_account, amount, transaction_type, status, description, created_at) " +
                                      "VALUES (?, 'SYSTEM_REFUND', ?, ?, 'REFUND', 'SUCCESS', 'Hoan tien do su co phan manh mang', ?)";
                try (PreparedStatement psLog = conn.prepareStatement(logRefundSql)) {
                    psLog.setString(1, "REFUND-" + requestId);
                    psLog.setString(2, senderAccount);
                    psLog.setBigDecimal(3, amount);
                    psLog.setTimestamp(4, Timestamp.valueOf(LocalDateTime.now()));
                    psLog.executeUpdate();
                }

                String updateKeySql = "UPDATE idempotency_keys SET status = 'FAILED_REFUNDED' WHERE request_id = ?";
                try (PreparedStatement psUpd = conn.prepareStatement(updateKeySql)) {
                    psUpd.setString(1, requestId);
                    psUpd.executeUpdate();
                }

                conn.commit();
                System.out.println("[Reconciliation] ĐÃ BÙ TRỪ THÀNH CÔNG: Hoàn " + amount + " cho tài khoản " + senderAccount);
            } else {
                String updateSuccessKey = "UPDATE idempotency_keys SET status = 'SUCCESS' WHERE request_id = ?";
                try (PreparedStatement psUpd = conn.prepareStatement(updateSuccessKey)) {
                    psUpd.setString(1, requestId);
                    psUpd.executeUpdate();
                }
                conn.commit();
            }

        } catch (Exception e) {
            if (conn != null) try { conn.rollback(); } catch (SQLException ignored) {}
            System.err.println("[Reconciliation] Thất bại khi giải quyết giao dịch " + requestId + ": " + e.getMessage());
        } finally {
            if (conn != null) try { conn.close(); } catch (SQLException ignored) {}
        }
    }

    public void stop() {
        scheduler.shutdownNow();
    }
}

