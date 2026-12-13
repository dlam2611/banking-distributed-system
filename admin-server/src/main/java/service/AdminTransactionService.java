package service;

import dto.admin.AdminTransactionKeyDTO;
import dto.admin.AdminTransactionQueryDTO;
import model.Transaction;
import protocol.Status;
import repository.AdminTransactionRepository;
import repository.TransactionPage;
import util.JsonUtil;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Nghiệp vụ tra cứu lịch sử giao dịch (chỉ đọc).
 */
public class AdminTransactionService {

    private static final int MAX_PAGE_SIZE = 200;

    private final AdminTransactionRepository transactionRepository;

    public AdminTransactionService() {
        this(new AdminTransactionRepository());
    }

    public AdminTransactionService(AdminTransactionRepository transactionRepository) {
        this.transactionRepository = transactionRepository;
    }

    public ServiceResult list(AdminTransactionQueryDTO query) {
        AdminTransactionQueryDTO normalized = normalizeQuery(query);
        try {
            TransactionPage page = transactionRepository.search(normalized);
            List<Transaction> rows = page != null && page.getRows() != null ? page.getRows() : new ArrayList<>();
            int total = page != null ? page.getTotal() : 0;
            BigDecimal totalAmount = page != null && page.getTotalAmount() != null
                    ? page.getTotalAmount() : BigDecimal.ZERO;
            int totalPages = normalized.getPageSize() > 0
                    ? (int) Math.ceil((double) total / normalized.getPageSize()) : 0;

            String message = "Tìm thấy " + total + " giao dịch (trang " + normalized.getPage()
                    + (totalPages > 0 ? "/" + totalPages : "") + ", tổng giá trị: " + totalAmount.toPlainString() + ")";
            return ServiceResult.success(message, JsonUtil.toTransactionListJson(rows));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi tra cứu giao dịch: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi tra cứu giao dịch: " + e.getMessage());
        }
    }

    public ServiceResult get(AdminTransactionKeyDTO dto) {
        if (dto == null || dto.getTransactionId() == null || dto.getTransactionId().trim().isEmpty()) {
            return ServiceResult.error(Status.INVALID_INPUT, "Mã giao dịch không được để trống!");
        }
        String transactionId = dto.getTransactionId().trim();
        String fromAccount = dto.getFromAccount() != null ? dto.getFromAccount().trim() : null;
        try {
            Transaction transaction = transactionRepository.findById(transactionId, fromAccount);
            if (transaction == null) {
                return ServiceResult.error(Status.NOT_FOUND, "Không tìm thấy giao dịch [" + transactionId + "]!");
            }
            return ServiceResult.success("Lấy chi tiết giao dịch thành công!", JsonUtil.toJson(transaction));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi lấy chi tiết giao dịch: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi lấy giao dịch: " + e.getMessage());
        }
    }

    public ServiceResult summary(AdminTransactionQueryDTO query) {
        AdminTransactionQueryDTO normalized = normalizeQuery(query);
        try {
            Map<String, String> summary = transactionRepository.summary(
                    normalized.getAccountId(), normalized.getFromDate(), normalized.getToDate());
            if (summary == null) {
                summary = new LinkedHashMap<>();
            }

            List<Map<String, String>> rows = new ArrayList<>();
            rows.add(metricRow("totalTransactions", valueOr(summary, "totalTransactions", "0")));
            rows.add(metricRow("totalCreditAmount", valueOr(summary, "totalCreditAmount", "0")));
            rows.add(metricRow("totalDebitAmount", valueOr(summary, "totalDebitAmount", "0")));
            rows.add(metricRow("totalAmount", valueOr(summary, "totalAmount", "0")));
            rows.add(metricRow("accountId", valueOr(summary, "accountId",
                    normalized.getAccountId() != null ? normalized.getAccountId() : "")));
            rows.add(metricRow("fromDate", valueOr(summary, "fromDate",
                    normalized.getFromDate() != null ? normalized.getFromDate().toString() : "")));
            rows.add(metricRow("toDate", valueOr(summary, "toDate",
                    normalized.getToDate() != null ? normalized.getToDate().toString() : "")));

            return ServiceResult.success("Tổng hợp giao dịch thành công!", JsonUtil.toMapListJson(rows));
        } catch (SQLException e) {
            System.err.println("[admin-server] Lỗi SQL khi tổng hợp giao dịch: " + e.getMessage());
            return ServiceResult.error(Status.INTERNAL_ERROR, "Lỗi cơ sở dữ liệu khi tổng hợp giao dịch: " + e.getMessage());
        }
    }

    private static Map<String, String> metricRow(String metric, String value) {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("metric", metric);
        row.put("value", value != null ? value : "");
        return row;
    }

    private static String valueOr(Map<String, String> map, String key, String fallback) {
        String value = map.get(key);
        if (value == null || value.trim().isEmpty() || "null".equalsIgnoreCase(value.trim())) {
            return fallback;
        }
        return value;
    }

    private static AdminTransactionQueryDTO normalizeQuery(AdminTransactionQueryDTO query) {
        AdminTransactionQueryDTO result = query != null ? query : new AdminTransactionQueryDTO();
        if (result.getPage() < 1) {
            result.setPage(1);
        }
        if (result.getPageSize() < 1) {
            result.setPageSize(20);
        }
        if (result.getPageSize() > MAX_PAGE_SIZE) {
            result.setPageSize(MAX_PAGE_SIZE);
        }
        if (result.getAccountId() != null && result.getAccountId().trim().isEmpty()) {
            result.setAccountId(null);
        }
        if (result.getStatus() != null && result.getStatus().trim().isEmpty()) {
            result.setStatus(null);
        } else if (result.getStatus() != null) {
            result.setStatus(result.getStatus().trim().toUpperCase());
        }
        if (result.getTransactionType() != null && result.getTransactionType().trim().isEmpty()) {
            result.setTransactionType(null);
        } else if (result.getTransactionType() != null) {
            result.setTransactionType(result.getTransactionType().trim().toUpperCase());
        }
        if (result.getKeyword() != null && result.getKeyword().trim().isEmpty()) {
            result.setKeyword(null);
        }
        return result;
    }
}
