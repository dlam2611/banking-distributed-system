package repository;

import model.Transaction;

import java.math.BigDecimal;
import java.util.List;

/**
 * Kết quả phân trang lịch sử giao dịch: 1 trang dữ liệu + tổng số bản ghi + tổng số tiền
 * của toàn bộ tập kết quả (không chỉ trang hiện tại).
 */
public class TransactionPage {

    private final List<Transaction> rows;
    private final int total;
    private final BigDecimal totalAmount;

    public TransactionPage(List<Transaction> rows, int total, BigDecimal totalAmount) {
        this.rows = rows;
        this.total = total;
        this.totalAmount = totalAmount != null ? totalAmount : BigDecimal.ZERO;
    }

    public List<Transaction> getRows() {
        return rows;
    }

    public int getTotal() {
        return total;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }
}
