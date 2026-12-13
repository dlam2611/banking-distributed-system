package dto;

import java.math.BigDecimal;

/**
 * Payload nạp tiền / rút tiền của khách hàng.
 * Dùng chung cho Command.DEPOSIT và Command.WITHDRAW (khác nhau ở nghiệp vụ phía server).
 */
public class CashDTO {

    private BigDecimal amount;
    private String pin;
    private String description;

    public CashDTO() {
    }

    public CashDTO(BigDecimal amount, String pin, String description) {
        this.amount = amount;
        this.pin = pin;
        this.description = description;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getPin() {
        return pin;
    }

    public void setPin(String pin) {
        this.pin = pin;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }
}
