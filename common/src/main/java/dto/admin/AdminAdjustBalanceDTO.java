package dto.admin;

import java.math.BigDecimal;

/**
 * Payload điều chỉnh số dư tài khoản khách hàng (CREDIT: cộng, DEBIT: trừ).
 */
public class AdminAdjustBalanceDTO {

    public static final String MODE_CREDIT = "CREDIT";
    public static final String MODE_DEBIT = "DEBIT";

    private String accountId;
    private BigDecimal amount;
    private String mode;
    private String reason;

    public AdminAdjustBalanceDTO() {
        this.mode = MODE_CREDIT;
    }

    public String getAccountId() {
        return accountId;
    }

    public void setAccountId(String accountId) {
        this.accountId = accountId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
