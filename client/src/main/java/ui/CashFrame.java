package ui;

import dto.CashDTO;
import model.Account;
import model.Response;
import network.SocketClient;
import protocol.Status;
import ui.components.ModernButton;
import ui.components.ModernTextField;
import ui.theme.Theme;
import util.JsonUtil;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.math.BigDecimal;

/**
 * Màn hình NẠP TIỀN / RÚT TIỀN của khách hàng.
 * Dùng chung 1 frame với cờ isDeposit (true = nạp, false = rút).
 */
public class CashFrame extends JFrame {

    private Account account;
    private final HomeFrame parentHome;
    private final boolean isDeposit;
    private final SocketClient socketClient = SocketClient.getInstance();

    private final JLabel balanceLabel = new JLabel();
    private final ModernTextField amountField = new ModernTextField("Số tiền (VNĐ)", null);
    private final JPasswordField pinField = new JPasswordField();
    private final ModernTextField descField = new ModernTextField("Nội dung (không bắt buộc)", null);
    private final ModernButton submitBtn;

    public CashFrame(Account account, HomeFrame parentHome, boolean isDeposit) {
        this.account = account;
        this.parentHome = parentHome;
        this.isDeposit = isDeposit;

        setTitle("NexBank Digital - " + (isDeposit ? "Nạp tiền" : "Rút tiền"));
        setSize(520, 620);
        setMinimumSize(new Dimension(460, 560));
        setLocationRelativeTo(parentHome);
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        getContentPane().setBackground(Theme.BACKGROUND);
        setLayout(new BorderLayout());

        submitBtn = ModernButton.createPrimary(isDeposit ? "XÁC NHẬN NẠP TIỀN" : "XÁC NHẬN RÚT TIỀN");
        submitBtn.addActionListener(e -> handleSubmit());

        add(createHeader(), BorderLayout.NORTH);
        add(createBody(), BorderLayout.CENTER);

        updateBalanceLabel();
        // Doc so du THUC TE tu server ngay khi mo man hinh (khong dung cache UI)
        new Thread(this::refreshAccountAndHome, "cash-refresh-balance").start();
    }

    private JPanel createHeader() {
        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(Theme.PRIMARY);
        header.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));

        JLabel back = new JLabel("‹ Quay lại");
        back.setForeground(Color.WHITE);
        back.setFont(new Font("Segoe UI", Font.BOLD, 14));
        back.setCursor(Theme.HAND_CURSOR);
        back.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                dispose();
            }
        });
        header.add(back, BorderLayout.WEST);

        JLabel title = new JLabel(isDeposit ? "Nạp tiền vào tài khoản" : "Rút tiền từ tài khoản");
        title.setForeground(Color.WHITE);
        title.setFont(new Font("Segoe UI", Font.BOLD, 18));
        title.setHorizontalAlignment(JLabel.CENTER);
        header.add(title, BorderLayout.CENTER);

        JLabel placeholder = new JLabel("      ");
        header.add(placeholder, BorderLayout.EAST);
        return header;
    }

    private JPanel createBody() {
        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBackground(Theme.BACKGROUND);
        body.setBorder(BorderFactory.createEmptyBorder(18, 26, 18, 26));

        JPanel balanceCard = new JPanel();
        balanceCard.setLayout(new BoxLayout(balanceCard, BoxLayout.Y_AXIS));
        balanceCard.setBackground(Theme.CARD_BG);
        balanceCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.CARD_BORDER, 1, true),
                BorderFactory.createEmptyBorder(12, 16, 12, 16)));
        balanceCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 74));

        JLabel balTitle = new JLabel("Số dư khả dụng");
        balTitle.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        balTitle.setForeground(Theme.TEXT_MUTED);
        balTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        balanceLabel.setFont(new Font("Segoe UI", Font.BOLD, 20));
        balanceLabel.setForeground(Theme.PRIMARY);
        balanceLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        balanceCard.add(balTitle);
        balanceCard.add(balanceLabel);

        body.add(balanceCard);
        body.add(Box.createVerticalStrut(16));

        body.add(sectionLabel(isDeposit ? "SỐ TIỀN NẠP (VNĐ)" : "SỐ TIỀN RÚT (VNĐ)"));
        amountField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
        amountField.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(amountField);
        body.add(Box.createVerticalStrut(14));

        body.add(sectionLabel("MÃ PIN GIAO DỊCH (6 SỐ)"));
        pinField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
        pinField.setAlignmentX(Component.LEFT_ALIGNMENT);
        pinField.setFont(new Font("Segoe UI", Font.PLAIN, 16));
        pinField.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.CARD_BORDER, 1, true),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)));
        body.add(pinField);
        body.add(Box.createVerticalStrut(14));

        body.add(sectionLabel("NỘI DUNG GIAO DỊCH"));
        descField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
        descField.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(descField);
        body.add(Box.createVerticalStrut(8));

        JLabel note = new JLabel(isDeposit
                ? "Tiền nạp được cộng ngay vào số dư và ghi nhận lịch sử giao dịch."
                : "Tiền rút bị trừ khỏi số dư và ghi nhận lịch sử giao dịch.");
        note.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        note.setForeground(Theme.TEXT_MUTED);
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(note);

        body.add(Box.createVerticalStrut(18));
        submitBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
        submitBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(submitBtn);

        return body;
    }

    private JLabel sectionLabel(String text) {
        JLabel label = new JLabel(text);
        label.setFont(new Font("Segoe UI", Font.BOLD, 12));
        label.setForeground(Theme.TEXT_MUTED);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private void updateBalanceLabel() {
        if (account != null && account.getBalance() != null) {
            balanceLabel.setText(String.format("%,.0f VNĐ", account.getBalance().doubleValue()));
        } else {
            balanceLabel.setText("--");
        }
    }

    private void handleSubmit() {
        if (account == null || account.getAccountId() == null) {
            JOptionPane.showMessageDialog(this, "Không xác định được tài khoản!", "Lỗi", JOptionPane.ERROR_MESSAGE);
            return;
        }

        String rawAmount = amountField.getText() == null ? "" : amountField.getText().trim()
                .replace(".", "").replace(",", "").replace(" ", "");
        if (rawAmount.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập số tiền!", "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
            return;
        }

        BigDecimal amount;
        try {
            amount = new BigDecimal(rawAmount);
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "Số tiền không hợp lệ!", "Lỗi", JOptionPane.ERROR_MESSAGE);
            return;
        }
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            JOptionPane.showMessageDialog(this, "Số tiền phải lớn hơn 0!", "Lỗi", JOptionPane.ERROR_MESSAGE);
            return;
        }

        String pin = new String(pinField.getPassword());
        if (pin.trim().isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập mã PIN!", "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
            return;
        }

        CashDTO dto = new CashDTO(amount, pin.trim(), descField.getText());

        submitBtn.setEnabled(false);
        submitBtn.setText("ĐANG XỬ LÝ...");

        new Thread(() -> {
            Response response;
            try {
                response = isDeposit
                        ? socketClient.deposit(account.getAccountId(), dto)
                        : socketClient.withdraw(account.getAccountId(), dto);
            } catch (Exception ex) {
                response = Response.error(null, Status.INTERNAL_ERROR, "Lỗi kết nối: " + ex.getMessage());
            }
            final Response res = response;
            SwingUtilities.invokeLater(() -> {
                submitBtn.setEnabled(true);
                submitBtn.setText(isDeposit ? "XÁC NHẬN NẠP TIỀN" : "XÁC NHẬN RÚT TIỀN");

                if (res == null) {
                    JOptionPane.showMessageDialog(this, "Không nhận được phản hồi từ máy chủ!",
                            "Lỗi", JOptionPane.ERROR_MESSAGE);
                    return;
                }

                if (res.getStatus() == Status.SUCCESS) {
                    refreshAccountAndHome();
                    JOptionPane.showMessageDialog(this,
                            res.getMessage() + "\n\nSố dư mới: " + formatBalance(account.getBalance()),
                            isDeposit ? "Nạp tiền thành công" : "Rút tiền thành công",
                            JOptionPane.INFORMATION_MESSAGE);
                    amountField.setText("");
                    pinField.setText("");
                    descField.setText("");
                } else {
                    JOptionPane.showMessageDialog(this, res.getMessage(),
                            isDeposit ? "Nạp tiền thất bại" : "Rút tiền thất bại",
                            JOptionPane.ERROR_MESSAGE);
                }
            });
        }).start();
    }

    private void refreshAccountAndHome() {
        try {
            Response check = socketClient.checkAccount(account.getAccountId());
            if (check != null && check.getStatus() == Status.SUCCESS && check.getData() != null) {
                Account updated = JsonUtil.fromJson(check.getData(), Account.class);
                if (updated != null) {
                    this.account = updated;
                    updateBalanceLabel();
                    if (parentHome != null) {
                        parentHome.updateAccountAndRefresh(updated);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private String formatBalance(BigDecimal value) {
        if (value == null) return "--";
        return String.format("%,.0f VNĐ", value.doubleValue());
    }
}
