package ui;

import client.AdminClient;
import dto.admin.AdminAccessLogQueryDTO;
import dto.admin.AdminAccountQueryDTO;
import dto.admin.AdminAccountStatusDTO;
import dto.admin.AdminAdjustBalanceDTO;
import dto.admin.AdminContainerActionDTO;
import dto.admin.AdminCreateAccountDTO;
import dto.admin.AdminCreateUserDTO;
import dto.admin.AdminResetPinDTO;
import dto.admin.AdminTableQueryDTO;
import dto.admin.AdminTransactionKeyDTO;
import dto.admin.AdminTransactionQueryDTO;
import dto.admin.AdminUpdateAccountDTO;
import model.AdminUser;
import model.Response;
import protocol.Status;
import util.AdminDataJson;
import util.JsonUtil;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Vector;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Admin Console (Swing) — giao diện quản trị của hệ thống ngân hàng phân tán.
 *
 * <p>Toàn bộ giao tiếp đi qua {@link AdminClient} (TCP tới module admin-server), KHÔNG dùng JDBC.
 * Các tab theo contract §9: Dashboard, Accounts, Transactions, Logs, Cluster &amp; Sync,
 * Data Inspector, Admin Users.
 */
public class AdminConsoleFrame extends JFrame {

    private static final long serialVersionUID = 1L;

    private static final Font FONT_PLAIN = new Font("Segoe UI", Font.PLAIN, 12);
    private static final Font FONT_BOLD = new Font("Segoe UI", Font.BOLD, 13);
    private static final Color COLOR_OK = new Color(20, 110, 55);
    private static final Color COLOR_ERROR = new Color(176, 32, 32);
    private static final Color COLOR_MUTED = new Color(90, 90, 90);
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final String ALL = "Tất cả";

    private static final List<String> ACCESS_LOG_PREFERRED = Arrays.asList(
            "log_id", "client_ip", "server_node", "command", "routing_key", "status", "message", "created_at");

    private static final List<String> AUDIT_LOG_PREFERRED = Arrays.asList(
            "log_id", "admin_id", "admin_username", "action", "target", "detail", "status", "client_ip", "created_at");

    private static final List<String> INSPECTOR_NODES = Arrays.asList(
            "COORDINATOR (5433)",
            "WORKER_1_PRIMARY (5441)",
            "WORKER_1_STANDBY (5442)",
            "WORKER_2_PRIMARY (5451)",
            "WORKER_2_STANDBY (5452)");

    private static final List<String> INSPECTOR_TABLES = Arrays.asList(
            "accounts", "transactions", "idempotency_keys", "admin_users", "admin_audit_logs",
            "system_access_logs", "admin_sync_outbox", "[Bảng tùy chọn]");

    private static final Map<String, String> NODE_TO_CONTAINER = new LinkedHashMap<>();

    static {
        NODE_TO_CONTAINER.put("COORDINATOR", "citus_coordinator");
        NODE_TO_CONTAINER.put("WORKER_1_PRIMARY", "citus_worker_1");
        NODE_TO_CONTAINER.put("WORKER_1_STANDBY", "citus_worker_1_standby");
        NODE_TO_CONTAINER.put("WORKER_2_PRIMARY", "citus_worker_2");
        NODE_TO_CONTAINER.put("WORKER_2_STANDBY", "citus_worker_2_standby");
    }

    private final AdminClient client;
    private AdminUser currentAdmin;
    private boolean authenticated;

    private JTabbedPane tabs;
    private JLabel statusLabel;
    private JLabel userLabel;
    private JTextArea syncLogArea;

    // ---------- Dashboard ----------
    private DefaultTableModel dashboardModel;
    private JLabel dashboardStatusLabel;

    // ---------- Accounts ----------
    private JTextField accKeywordField;
    private JComboBox<String> accStatusCombo;
    private JComboBox<String> accSortByCombo;
    private JComboBox<String> accSortDirCombo;
    private JComboBox<Integer> accPageSizeCombo;
    private DefaultTableModel accountModel;
    private JTable accountTable;
    private JLabel accountStatusLabel;
    private JButton accountPrevBtn;
    private JButton accountNextBtn;
    private int accountPage = 1;
    private List<Map<String, String>> accountPageRows = new ArrayList<>();

    // ---------- Transactions ----------
    private JTextField txAccountField;
    private JComboBox<String> txTypeCombo;
    private JComboBox<String> txStatusCombo;
    private JTextField txKeywordField;
    private JTextField txFromDateField;
    private JTextField txToDateField;
    private JTextField txMinAmountField;
    private JTextField txMaxAmountField;
    private JComboBox<Integer> txPageSizeCombo;
    private DefaultTableModel txModel;
    private JTable txTable;
    private JLabel txStatusLabel;
    private JButton txPrevBtn;
    private JButton txNextBtn;
    private int txPage = 1;
    private List<Map<String, String>> txPageRows = new ArrayList<>();

    // ---------- Logs ----------
    private DefaultTableModel accessLogModel;
    private JTable accessLogTable;
    private JTextField accessLogLimitField;
    private JComboBox<String> accessLogCommandCombo;
    private JComboBox<String> accessLogStatusCombo;
    private JTextField accessLogKeywordField;
    private JLabel accessLogStatusLabel;

    private DefaultTableModel auditLogModel;
    private JTable auditLogTable;
    private JTextField auditLogLimitField;
    private JTextField auditLogKeywordField;
    private JLabel auditLogStatusLabel;

    // ---------- Cluster & Sync ----------
    private DefaultTableModel clusterModel;
    private JTable clusterTable;
    private JTextArea clusterLogArea;
    private JLabel clusterStatusLabel;

    // ---------- Data Inspector ----------
    private JComboBox<String> inspectorNodeCombo;
    private JComboBox<String> inspectorTableCombo;
    private JTextField inspectorCustomField;
    private DefaultTableModel inspectorModel;
    private JTable inspectorTable;
    private JLabel inspectorStatusLabel;

    // ---------- Admin Users ----------
    private DefaultTableModel userModel;
    private JTable userTable;
    private JLabel userStatusLabel;

    public AdminConsoleFrame() {
        this.client = new AdminClient();

        setTitle("Hệ thống ngân hàng phân tán — Admin Console");
        setSize(1380, 860);
        setMinimumSize(new Dimension(1180, 720));
        setLocationRelativeTo(null);
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                handleExit();
            }
        });

        if (login()) {
            this.authenticated = true;
            buildUI();
            refreshAll();
        }
    }

    public boolean isAuthenticated() {
        return authenticated;
    }

    // ==================================================================
    //  Đăng nhập
    // ==================================================================

    private boolean login() {
        LoginDialog dialog = new LoginDialog(this);
        dialog.setVisible(true);
        if (dialog.getAdminUser() == null) {
            return false;
        }
        this.currentAdmin = dialog.getAdminUser();
        return true;
    }

    /** Dialog đăng nhập admin (ADMIN_LOGIN) hiển thị trước khi vào console. */
    private final class LoginDialog extends JDialog {
        private static final long serialVersionUID = 1L;

        private final JTextField usernameField = new JTextField(20);
        private final JPasswordField passwordField = new JPasswordField(20);
        private final JLabel messageLabel = new JLabel(" ");
        private final JButton loginBtn = new JButton("Đăng nhập");
        private final JButton exitBtn = new JButton("Thoát");
        private AdminUser adminUser;

        LoginDialog(JFrame owner) {
            super(owner, "Đăng nhập quản trị — Admin Console", true);
            setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            setResizable(false);

            JPanel root = new JPanel(new BorderLayout(10, 10));
            root.setBorder(BorderFactory.createEmptyBorder(16, 20, 14, 20));

            JLabel title = new JLabel("HỆ THỐNG NGÂN HÀNG PHÂN TÁN", SwingConstants.CENTER);
            title.setFont(new Font("Segoe UI", Font.BOLD, 16));
            JLabel subtitle = new JLabel("Đăng nhập bằng tài khoản quản trị (ADMIN_LOGIN) — admin server: "
                    + client.getEndpoint(), SwingConstants.CENTER);
            subtitle.setFont(FONT_PLAIN);
            subtitle.setForeground(COLOR_MUTED);

            JPanel header = new JPanel(new GridLayout(0, 1, 2, 2));
            header.add(title);
            header.add(subtitle);
            root.add(header, BorderLayout.NORTH);

            JPanel form = new JPanel(new GridLayout(2, 2, 10, 10));
            form.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));
            form.add(new JLabel("Tên đăng nhập:"));
            form.add(usernameField);
            form.add(new JLabel("Mật khẩu:"));
            form.add(passwordField);
            root.add(form, BorderLayout.CENTER);

            messageLabel.setForeground(COLOR_ERROR);
            messageLabel.setFont(FONT_PLAIN);

            JPanel south = new JPanel(new BorderLayout(4, 6));
            south.add(messageLabel, BorderLayout.NORTH);

            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 0));
            loginBtn.setFont(FONT_BOLD);
            exitBtn.setFont(FONT_PLAIN);
            buttons.add(loginBtn);
            buttons.add(exitBtn);
            south.add(buttons, BorderLayout.CENTER);
            root.add(south, BorderLayout.SOUTH);

            setContentPane(root);
            getRootPane().setDefaultButton(loginBtn);
            pack();
            setLocationRelativeTo(null);

            loginBtn.addActionListener(e -> doLogin());
            passwordField.addActionListener(e -> doLogin());
            exitBtn.addActionListener(e -> dispose());
        }

        private void doLogin() {
            String username = usernameField.getText().trim();
            String password = new String(passwordField.getPassword());
            if (username.isEmpty() || password.isEmpty()) {
                messageLabel.setText("Vui lòng nhập đầy đủ tên đăng nhập và mật khẩu!");
                return;
            }
            loginBtn.setEnabled(false);
            exitBtn.setEnabled(false);
            messageLabel.setForeground(COLOR_MUTED);
            messageLabel.setText("Đang đăng nhập tới " + client.getEndpoint() + " ...");

            new Thread(() -> {
                Response response = null;
                // Server có thể vừa khởi động: thử lại vài lần thay vì báo lỗi ngay
                for (int attempt = 1; attempt <= 5; attempt++) {
                    response = client.login(username, password);
                    if (response != null) {
                        break;
                    }
                    final int currentAttempt = attempt;
                    SwingUtilities.invokeLater(() -> {
                        messageLabel.setForeground(COLOR_MUTED);
                        messageLabel.setText("Chưa kết nối được tới admin server, đang thử lại ("
                                + currentAttempt + "/5)...");
                    });
                    try {
                        Thread.sleep(700L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                final Response finalResponse = response;
                SwingUtilities.invokeLater(() -> {
                    if (finalResponse != null && finalResponse.getStatus() == Status.SUCCESS) {
                        AdminUser user = JsonUtil.fromJson(finalResponse.getData(), AdminUser.class);
                        if (user == null) {
                            user = new AdminUser();
                            user.setUsername(username);
                            user.setRole("ADMIN");
                        }
                        this.adminUser = user;
                        dispose();
                        return;
                    }
                    loginBtn.setEnabled(true);
                    exitBtn.setEnabled(true);
                    messageLabel.setForeground(COLOR_ERROR);
                    if (finalResponse == null) {
                        messageLabel.setText("Không kết nối được tới admin server " + client.getEndpoint()
                                + ". Hãy chạy AdminServerApplication (nó tự mở giao diện này).");
                    } else {
                        String msg = finalResponse.getMessage() != null ? finalResponse.getMessage()
                                : ("Đăng nhập thất bại (" + finalResponse.getStatus() + ")");
                        messageLabel.setText(msg);
                    }
                });
            }, "admin-login").start();
        }

        AdminUser getAdminUser() {
            return adminUser;
        }
    }

    // ==================================================================
    //  Dựng khung UI chính
    // ==================================================================

    private void buildUI() {
        setJMenuBar(buildMenuBar());

        tabs = new JTabbedPane();
        tabs.setFont(FONT_BOLD);
        tabs.addTab("Dashboard", createDashboardPanel());
        tabs.addTab("Accounts (Tài khoản)", createAccountsPanel());
        tabs.addTab("Transactions (Giao dịch)", createTransactionsPanel());
        tabs.addTab("Logs (Nhật ký)", createLogsPanel());
        tabs.addTab("Cluster & Sync", createClusterPanel());
        tabs.addTab("Data Inspector", createInspectorPanel());
        tabs.addTab("Admin Users", createUsersPanel());

        JPanel root = new JPanel(new BorderLayout());
        root.add(tabs, BorderLayout.CENTER);
        root.add(buildStatusBar(), BorderLayout.SOUTH);
        setContentPane(root);
    }

    private JMenuBar buildMenuBar() {
        JMenuBar menuBar = new JMenuBar();

        JMenu systemMenu = new JMenu("Hệ thống");
        JMenuItem changePasswordItem = new JMenuItem("Đổi mật khẩu...");
        changePasswordItem.setAccelerator(KeyStroke.getKeyStroke("control P"));
        changePasswordItem.addActionListener(e -> handleChangePassword());
        JMenuItem logoutItem = new JMenuItem("Đăng xuất");
        logoutItem.setAccelerator(KeyStroke.getKeyStroke("control L"));
        logoutItem.addActionListener(e -> handleLogout());
        JMenuItem exitItem = new JMenuItem("Thoát");
        exitItem.addActionListener(e -> handleExit());
        systemMenu.add(changePasswordItem);
        systemMenu.addSeparator();
        systemMenu.add(logoutItem);
        systemMenu.add(exitItem);

        JMenu dataMenu = new JMenu("Dữ liệu");
        JMenuItem refreshItem = new JMenuItem("Làm mới tab hiện tại");
        refreshItem.setAccelerator(KeyStroke.getKeyStroke("F5"));
        refreshItem.addActionListener(e -> refreshCurrentTab());
        JMenuItem refreshAllItem = new JMenuItem("Làm mới toàn bộ");
        refreshAllItem.setAccelerator(KeyStroke.getKeyStroke("F6"));
        refreshAllItem.addActionListener(e -> refreshAll());
        dataMenu.add(refreshItem);
        dataMenu.add(refreshAllItem);

        JMenu helpMenu = new JMenu("Trợ giúp");
        JMenuItem aboutItem = new JMenuItem("Giới thiệu");
        aboutItem.addActionListener(e -> showAbout());
        helpMenu.add(aboutItem);

        menuBar.add(systemMenu);
        menuBar.add(dataMenu);
        menuBar.add(helpMenu);
        return menuBar;
    }

    private JPanel buildStatusBar() {
        statusLabel = new JLabel("Sẵn sàng");
        statusLabel.setFont(FONT_PLAIN);
        statusLabel.setBorder(BorderFactory.createEmptyBorder(5, 10, 5, 10));

        userLabel = new JLabel(userSummary() + "  ");
        userLabel.setFont(FONT_PLAIN);
        userLabel.setForeground(COLOR_MUTED);

        JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(200, 200, 200)));
        bar.add(statusLabel, BorderLayout.WEST);
        bar.add(userLabel, BorderLayout.EAST);
        return bar;
    }

    private String userSummary() {
        if (currentAdmin == null) {
            return "";
        }
        String role = currentAdmin.getRole() != null ? currentAdmin.getRole() : "?";
        String fullName = currentAdmin.getFullName() != null ? currentAdmin.getFullName() : currentAdmin.getUsername();
        return "Đăng nhập: " + fullName + " (" + role + ") — admin server " + client.getEndpoint();
    }

    // ==================================================================
    //  Dashboard
    // ==================================================================

    private JPanel createDashboardPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        JButton refreshBtn = new JButton("Làm mới số liệu");
        refreshBtn.addActionListener(e -> loadDashboard());
        dashboardStatusLabel = new JLabel("Chưa tải dữ liệu");
        dashboardStatusLabel.setFont(FONT_PLAIN);
        dashboardStatusLabel.setForeground(COLOR_MUTED);
        topBar.add(refreshBtn);
        topBar.add(dashboardStatusLabel);

        dashboardModel = readOnlyModel(new Object[]{"Chỉ số", "Giá trị"});
        JTable dashboardTable = createTable(dashboardModel);
        dashboardTable.getColumnModel().getColumn(0).setPreferredWidth(320);
        dashboardTable.getColumnModel().getColumn(1).setPreferredWidth(260);

        panel.add(topBar, BorderLayout.NORTH);
        panel.add(new JScrollPane(dashboardTable), BorderLayout.CENTER);
        return panel;
    }

    private void loadDashboard() {
        runAsync("Đang tải số liệu tổng quan...", () -> client.dashboardStats(), response -> {
            List<Map<String, String>> rows = AdminClient.parseMapList(response.getData());
            dashboardModel.setRowCount(0);
            for (Map<String, String> row : rows) {
                dashboardModel.addRow(new Object[]{dashboardLabel(v(row, "metric")), v(row, "value")});
            }
            dashboardStatusLabel.setText("Cập nhật lúc " + TIME_FMT.format(LocalDateTime.now())
                    + " — " + rows.size() + " chỉ số");
        });
    }

    private String dashboardLabel(String metric) {
        if (metric == null) {
            return "";
        }
        return switch (metric) {
            case "totalAccounts" -> "Tổng số tài khoản";
            case "activeAccounts" -> "Tài khoản đang hoạt động (ACTIVE)";
            case "lockedAccounts" -> "Tài khoản bị khóa (LOCKED)";
            case "totalTransactions" -> "Tổng số giao dịch";
            case "todayTransactions" -> "Giao dịch trong hôm nay";
            case "pendingSyncs" -> "Bản ghi chờ đồng bộ (outbox PENDING)";
            case "citusCoordinator" -> "Citus Coordinator (5433)";
            case "worker1Primary" -> "Worker 1 — Primary (5441)";
            case "worker1Standby" -> "Worker 1 — Standby (5442)";
            case "worker2Primary" -> "Worker 2 — Primary (5451)";
            case "worker2Standby" -> "Worker 2 — Standby (5452)";
            case "bankServer1" -> "Bank Server 1 (8080)";
            case "bankServer2" -> "Bank Server 2 (8081)";
            case "loadBalancer" -> "Load Balancer (9000)";
            default -> metric;
        };
    }

    // ==================================================================
    //  Accounts
    // ==================================================================

    private JPanel createAccountsPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        filters.add(new JLabel("Từ khóa:"));
        accKeywordField = new JTextField(16);
        accKeywordField.addActionListener(e -> loadAccounts(1));
        filters.add(accKeywordField);

        filters.add(new JLabel("Trạng thái:"));
        accStatusCombo = new JComboBox<>(new String[]{ALL, "ACTIVE", "LOCKED"});
        filters.add(accStatusCombo);

        filters.add(new JLabel("Sắp xếp theo:"));
        accSortByCombo = new JComboBox<>(new String[]{"created_at", "account_id", "full_name", "balance", "status"});
        filters.add(accSortByCombo);

        accSortDirCombo = new JComboBox<>(new String[]{"DESC", "ASC"});
        filters.add(accSortDirCombo);

        filters.add(new JLabel("Cỡ trang:"));
        accPageSizeCombo = new JComboBox<>(new Integer[]{10, 20, 50, 100});
        accPageSizeCombo.setSelectedItem(20);
        filters.add(accPageSizeCombo);

        JButton searchBtn = new JButton("Tìm / Lọc");
        searchBtn.addActionListener(e -> loadAccounts(1));
        filters.add(searchBtn);

        JButton clearFilterBtn = new JButton("Xóa lọc");
        clearFilterBtn.addActionListener(e -> {
            accKeywordField.setText("");
            accStatusCombo.setSelectedIndex(0);
            accSortByCombo.setSelectedIndex(0);
            accSortDirCombo.setSelectedIndex(0);
            loadAccounts(1);
        });
        filters.add(clearFilterBtn);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        JButton refreshBtn = new JButton("Làm mới");
        refreshBtn.addActionListener(e -> loadAccounts(accountPage));
        JButton createBtn = new JButton("Tạo tài khoản");
        createBtn.addActionListener(e -> handleCreateAccount());
        JButton detailBtn = new JButton("Chi tiết");
        detailBtn.addActionListener(e -> handleAccountDetail());
        JButton updateBtn = new JButton("Cập nhật hồ sơ");
        updateBtn.addActionListener(e -> handleUpdateProfile());
        JButton lockBtn = new JButton("Khóa tài khoản");
        lockBtn.addActionListener(e -> handleAccountStatus("LOCKED"));
        JButton unlockBtn = new JButton("Mở khóa tài khoản");
        unlockBtn.addActionListener(e -> handleAccountStatus("ACTIVE"));
        JButton resetPinBtn = new JButton("Reset PIN");
        resetPinBtn.addActionListener(e -> handleResetPin());
        JButton resetLoginBtn = new JButton("Mở khóa đăng nhập");
        resetLoginBtn.addActionListener(e -> handleResetLogin());
        JButton adjustBtn = new JButton("Điều chỉnh số dư");
        adjustBtn.addActionListener(e -> handleAdjustBalance());

        actions.add(refreshBtn);
        actions.add(createBtn);
        actions.add(detailBtn);
        actions.add(updateBtn);
        actions.add(lockBtn);
        actions.add(unlockBtn);
        actions.add(resetPinBtn);
        actions.add(resetLoginBtn);
        actions.add(adjustBtn);

        JPanel north = new JPanel(new GridLayout(0, 1, 2, 2));
        north.add(filters);
        north.add(actions);

        accountModel = readOnlyModel(new Object[]{
                "Account ID", "Họ và tên", "CCCD", "Điện thoại", "Số dư", "Trạng thái",
                "PIN sai", "Khóa PIN đến", "Login sai", "Khóa login đến", "Tạo lúc"});
        accountTable = createTable(accountModel);
        accountTable.getColumnModel().getColumn(5).setCellRenderer(new StatusRenderer());

        accountPrevBtn = new JButton("Trang trước");
        accountPrevBtn.addActionListener(e -> loadAccounts(accountPage - 1));
        accountNextBtn = new JButton("Trang sau");
        accountNextBtn.addActionListener(e -> loadAccounts(accountPage + 1));
        accountStatusLabel = new JLabel("Chưa tải dữ liệu");

        JPanel pager = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        pager.add(accountPrevBtn);
        pager.add(accountNextBtn);
        pager.add(accountStatusLabel);

        syncLogArea = new JTextArea(5, 40);
        syncLogArea.setEditable(false);
        syncLogArea.setFont(new Font("Consolas", Font.PLAIN, 12));
        syncLogArea.setBackground(new Color(248, 248, 248));
        JPanel syncPanel = new JPanel(new BorderLayout());
        syncPanel.setBorder(BorderFactory.createTitledBorder("Kết quả đồng bộ sang node standby (sau mỗi thao tác ghi)"));
        syncPanel.add(new JScrollPane(syncLogArea), BorderLayout.CENTER);

        JPanel tablePanel = new JPanel(new BorderLayout(4, 4));
        tablePanel.add(new JScrollPane(accountTable), BorderLayout.CENTER);
        tablePanel.add(pager, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tablePanel, syncPanel);
        split.setResizeWeight(0.72);

        panel.add(north, BorderLayout.NORTH);
        panel.add(split, BorderLayout.CENTER);
        return panel;
    }

    private void loadAccounts(int page) {
        int targetPage = Math.max(1, page);
        AdminAccountQueryDTO query = new AdminAccountQueryDTO();
        query.setKeyword(accKeywordField.getText().trim());
        String status = (String) accStatusCombo.getSelectedItem();
        query.setStatus(ALL.equals(status) ? null : status);
        query.setPage(targetPage);
        query.setPageSize((Integer) accPageSizeCombo.getSelectedItem());
        query.setSortBy((String) accSortByCombo.getSelectedItem());
        query.setSortDir((String) accSortDirCombo.getSelectedItem());

        runAsync("Đang tải danh sách tài khoản (trang " + targetPage + ")...",
                () -> client.accountList(query),
                response -> {
                    accountPage = targetPage;
                    accountPageRows = AdminClient.parseMapList(response.getData());
                    accountModel.setRowCount(0);
                    for (Map<String, String> row : accountPageRows) {
                        accountModel.addRow(new Object[]{
                                v(row, "accountId"), v(row, "fullName"), v(row, "cccd"), v(row, "phone"),
                                v(row, "balance"), v(row, "status"), v(row, "failedPinAttempts"),
                                v(row, "pinLockedUntil"), v(row, "failedLoginAttempts"),
                                v(row, "loginLockedUntil"), v(row, "createdAt")});
                    }
                    int pageSize = query.getPageSize();
                    accountStatusLabel.setText("Trang " + accountPage + " — " + accountPageRows.size() + " tài khoản");
                    accountPrevBtn.setEnabled(accountPage > 1);
                    accountNextBtn.setEnabled(accountPageRows.size() >= pageSize);
                });
    }

    private Map<String, String> selectedAccount() {
        int viewRow = accountTable.getSelectedRow();
        if (viewRow < 0) {
            showInfo("Vui lòng chọn một tài khoản trong bảng trước!");
            return null;
        }
        int modelRow = accountTable.convertRowIndexToModel(viewRow);
        if (modelRow < 0 || modelRow >= accountPageRows.size()) {
            showInfo("Không xác định được tài khoản đang chọn!");
            return null;
        }
        return accountPageRows.get(modelRow);
    }

    private void handleCreateAccount() {
        JTextField idField = new JTextField();
        JTextField nameField = new JTextField();
        JTextField cccdField = new JTextField();
        JTextField phoneField = new JTextField();
        JPasswordField passwordField = new JPasswordField();
        JTextField pinField = new JTextField();
        JTextField balanceField = new JTextField("0");

        JPanel form = new JPanel(new GridLayout(0, 2, 8, 8));
        form.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        form.add(new JLabel("Số tài khoản (6-20 chữ số):"));
        form.add(idField);
        form.add(new JLabel("Họ và tên:"));
        form.add(nameField);
        form.add(new JLabel("CCCD (9-12 chữ số):"));
        form.add(cccdField);
        form.add(new JLabel("Điện thoại (10-11 chữ số):"));
        form.add(phoneField);
        form.add(new JLabel("Mật khẩu (>= 6 ký tự):"));
        form.add(passwordField);
        form.add(new JLabel("Mã PIN (6 chữ số):"));
        form.add(pinField);
        form.add(new JLabel("Số dư ban đầu:"));
        form.add(balanceField);

        int choice = JOptionPane.showConfirmDialog(this, form, "Tạo tài khoản khách hàng",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }

        String accountId = idField.getText().trim();
        String fullName = nameField.getText().trim();
        String cccd = cccdField.getText().trim();
        String phone = phoneField.getText().trim();
        String password = new String(passwordField.getPassword());
        String pin = pinField.getText().trim();
        BigDecimal balance;
        try {
            balance = new BigDecimal(balanceField.getText().trim());
        } catch (Exception e) {
            showError("Số dư ban đầu không hợp lệ!");
            return;
        }
        if (!accountId.matches("^[0-9]{6,20}$")) {
            showError("Số tài khoản chỉ gồm 6-20 chữ số!");
            return;
        }
        if (fullName.isEmpty() || !cccd.matches("^[0-9]{9,12}$") || !phone.matches("^[0-9]{10,11}$")) {
            showError("Họ tên / CCCD (9-12 số) / điện thoại (10-11 số) không hợp lệ!");
            return;
        }
        if (password.length() < 6) {
            showError("Mật khẩu phải có ít nhất 6 ký tự!");
            return;
        }
        if (!pin.matches("^[0-9]{6}$")) {
            showError("Mã PIN phải gồm đúng 6 chữ số!");
            return;
        }
        if (balance.compareTo(BigDecimal.ZERO) < 0) {
            showError("Số dư ban đầu không được âm!");
            return;
        }

        AdminCreateAccountDTO dto = new AdminCreateAccountDTO();
        dto.setAccountId(accountId);
        dto.setFullName(fullName);
        dto.setCccd(cccd);
        dto.setPhone(phone);
        dto.setPassword(password);
        dto.setPin(pin);
        dto.setInitialBalance(balance);

        runAsync("Đang tạo tài khoản " + accountId + " và đồng bộ...",
                () -> client.accountCreate(dto),
                response -> {
                    handleWriteResult(response, "Tạo tài khoản " + accountId);
                    loadAccounts(1);
                });
    }

    private void handleAccountDetail() {
        Map<String, String> account = selectedAccount();
        if (account == null) {
            return;
        }
        String accountId = v(account, "accountId");
        runAsync("Đang tải chi tiết tài khoản " + accountId + "...",
                () -> client.accountGet(accountId),
                response -> {
                    Map<String, String> detail = AdminClient.parseMap(response.getData());
                    if (detail.isEmpty()) {
                        detail = account;
                    }
                    showMapDetailDialog("Chi tiết tài khoản " + accountId, detail, new String[][]{
                            {"Mã tài khoản", "accountId"},
                            {"Họ và tên", "fullName"},
                            {"CCCD", "cccd"},
                            {"Điện thoại", "phone"},
                            {"Số dư", "balance"},
                            {"Trạng thái", "status"},
                            {"Tạo lúc", "createdAt"},
                            {"Số lần sai PIN", "failedPinAttempts"},
                            {"Khóa PIN đến", "pinLockedUntil"},
                            {"Số lần sai đăng nhập", "failedLoginAttempts"},
                            {"Khóa đăng nhập đến", "loginLockedUntil"}});
                });
    }

    private void handleUpdateProfile() {
        Map<String, String> account = selectedAccount();
        if (account == null) {
            return;
        }
        String accountId = v(account, "accountId");
        JTextField nameField = new JTextField(v(account, "fullName"));
        JTextField cccdField = new JTextField(v(account, "cccd"));
        JTextField phoneField = new JTextField(v(account, "phone"));

        JPanel form = new JPanel(new GridLayout(0, 2, 8, 8));
        form.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        form.add(new JLabel("Họ và tên:"));
        form.add(nameField);
        form.add(new JLabel("CCCD:"));
        form.add(cccdField);
        form.add(new JLabel("Điện thoại:"));
        form.add(phoneField);

        int choice = JOptionPane.showConfirmDialog(this, form, "Cập nhật hồ sơ tài khoản " + accountId,
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }

        AdminUpdateAccountDTO dto = new AdminUpdateAccountDTO();
        dto.setAccountId(accountId);
        dto.setFullName(nameField.getText().trim());
        dto.setCccd(cccdField.getText().trim());
        dto.setPhone(phoneField.getText().trim());

        runAsync("Đang cập nhật hồ sơ tài khoản " + accountId + "...",
                () -> client.accountUpdate(dto),
                response -> {
                    handleWriteResult(response, "Cập nhật hồ sơ " + accountId);
                    loadAccounts(accountPage);
                });
    }

    private void handleAccountStatus(String newStatus) {
        Map<String, String> account = selectedAccount();
        if (account == null) {
            return;
        }
        String accountId = v(account, "accountId");
        String label = "LOCKED".equals(newStatus) ? "khóa" : "mở khóa";
        if (!confirmYes("Bạn có chắc muốn " + label + " tài khoản " + accountId + "?")) {
            return;
        }
        AdminAccountStatusDTO dto = new AdminAccountStatusDTO(accountId, newStatus, "Admin console: " + label + " tài khoản");
        runAsync("Đang " + label + " tài khoản " + accountId + "...",
                () -> client.accountStatus(dto),
                response -> {
                    handleWriteResult(response, "Đổi trạng thái " + accountId + " -> " + newStatus);
                    loadAccounts(accountPage);
                });
    }

    private void handleResetPin() {
        Map<String, String> account = selectedAccount();
        if (account == null) {
            return;
        }
        String accountId = v(account, "accountId");
        String newPin = JOptionPane.showInputDialog(this, "Nhập mã PIN mới (6 chữ số) cho tài khoản " + accountId + ":",
                "Reset PIN", JOptionPane.QUESTION_MESSAGE);
        if (newPin == null) {
            return;
        }
        newPin = newPin.trim();
        if (!newPin.matches("^[0-9]{6}$")) {
            showError("Mã PIN phải gồm đúng 6 chữ số!");
            return;
        }
        AdminResetPinDTO dto = new AdminResetPinDTO(accountId, newPin);
        runAsync("Đang đặt lại PIN cho tài khoản " + accountId + "...",
                () -> client.accountResetPin(dto),
                response -> {
                    handleWriteResult(response, "Reset PIN " + accountId);
                    loadAccounts(accountPage);
                });
    }

    private void handleResetLogin() {
        Map<String, String> account = selectedAccount();
        if (account == null) {
            return;
        }
        String accountId = v(account, "accountId");
        if (!confirmYes("Mở khóa đăng nhập/PIN cho tài khoản " + accountId + "?")) {
            return;
        }
        runAsync("Đang mở khóa đăng nhập cho tài khoản " + accountId + "...",
                () -> client.accountResetLogin(accountId),
                response -> {
                    handleWriteResult(response, "Mở khóa đăng nhập " + accountId);
                    loadAccounts(accountPage);
                });
    }

    private void handleAdjustBalance() {
        Map<String, String> account = selectedAccount();
        if (account == null) {
            return;
        }
        String accountId = v(account, "accountId");
        JTextField amountField = new JTextField();
        JComboBox<String> modeCombo = new JComboBox<>(new String[]{"CREDIT", "DEBIT"});
        JTextField reasonField = new JTextField();

        JPanel form = new JPanel(new GridLayout(0, 2, 8, 8));
        form.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        form.add(new JLabel("Số dư hiện tại:"));
        form.add(new JLabel(v(account, "balance")));
        form.add(new JLabel("Số tiền:"));
        form.add(amountField);
        form.add(new JLabel("Chế độ (CREDIT = cộng, DEBIT = trừ):"));
        form.add(modeCombo);
        form.add(new JLabel("Lý do:"));
        form.add(reasonField);

        int choice = JOptionPane.showConfirmDialog(this, form, "Điều chỉnh số dư tài khoản " + accountId,
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }

        BigDecimal amount;
        try {
            amount = new BigDecimal(amountField.getText().trim());
        } catch (Exception e) {
            showError("Số tiền không hợp lệ!");
            return;
        }
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            showError("Số tiền phải lớn hơn 0!");
            return;
        }

        AdminAdjustBalanceDTO dto = new AdminAdjustBalanceDTO();
        dto.setAccountId(accountId);
        dto.setAmount(amount);
        dto.setMode((String) modeCombo.getSelectedItem());
        dto.setReason(reasonField.getText().trim());

        runAsync("Đang điều chỉnh số dư tài khoản " + accountId + "...",
                () -> client.accountAdjustBalance(dto),
                response -> {
                    handleWriteResult(response, "Điều chỉnh số dư " + accountId + " (" + dto.getMode() + " " + amount + ")");
                    loadAccounts(accountPage);
                });
    }

    // ==================================================================
    //  Transactions
    // ==================================================================

    private JPanel createTransactionsPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        filters.add(new JLabel("Tài khoản:"));
        txAccountField = new JTextField(12);
        filters.add(txAccountField);

        filters.add(new JLabel("Loại:"));
        txTypeCombo = new JComboBox<>(new String[]{ALL, "TRANSFER", "DEPOSIT", "WITHDRAW", "RECEIVE", "ADMIN_CREDIT", "ADMIN_DEBIT"});
        filters.add(txTypeCombo);

        filters.add(new JLabel("Trạng thái:"));
        txStatusCombo = new JComboBox<>(new String[]{ALL, "SUCCESS", "FAILED", "PENDING"});
        filters.add(txStatusCombo);

        filters.add(new JLabel("Từ khóa:"));
        txKeywordField = new JTextField(12);
        filters.add(txKeywordField);

        filters.add(new JLabel("Từ ngày (yyyy-MM-dd):"));
        txFromDateField = new JTextField(10);
        filters.add(txFromDateField);

        filters.add(new JLabel("Đến ngày:"));
        txToDateField = new JTextField(10);
        filters.add(txToDateField);

        filters.add(new JLabel("Từ tiền:"));
        txMinAmountField = new JTextField(9);
        filters.add(txMinAmountField);

        filters.add(new JLabel("Đến tiền:"));
        txMaxAmountField = new JTextField(9);
        filters.add(txMaxAmountField);

        filters.add(new JLabel("Cỡ trang:"));
        txPageSizeCombo = new JComboBox<>(new Integer[]{10, 20, 50, 100});
        txPageSizeCombo.setSelectedItem(20);
        filters.add(txPageSizeCombo);

        JButton searchBtn = new JButton("Tìm giao dịch");
        searchBtn.addActionListener(e -> loadTransactions(1));
        filters.add(searchBtn);

        JButton clearBtn = new JButton("Xóa lọc");
        clearBtn.addActionListener(e -> {
            txAccountField.setText("");
            txTypeCombo.setSelectedIndex(0);
            txStatusCombo.setSelectedIndex(0);
            txKeywordField.setText("");
            txFromDateField.setText("");
            txToDateField.setText("");
            txMinAmountField.setText("");
            txMaxAmountField.setText("");
            loadTransactions(1);
        });
        filters.add(clearBtn);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        JButton summaryBtn = new JButton("Tổng hợp");
        summaryBtn.addActionListener(e -> handleTransactionSummary());
        JButton detailBtn = new JButton("Chi tiết giao dịch");
        detailBtn.addActionListener(e -> handleTransactionDetail());
        JButton exportBtn = new JButton("Xuất CSV");
        exportBtn.addActionListener(e -> handleExportCsv());
        JButton refreshBtn = new JButton("Làm mới");
        refreshBtn.addActionListener(e -> loadTransactions(txPage));
        actions.add(refreshBtn);
        actions.add(summaryBtn);
        actions.add(detailBtn);
        actions.add(exportBtn);

        txPrevBtn = new JButton("Trang trước");
        txPrevBtn.addActionListener(e -> loadTransactions(txPage - 1));
        txNextBtn = new JButton("Trang sau");
        txNextBtn.addActionListener(e -> loadTransactions(txPage + 1));
        txStatusLabel = new JLabel("Chưa tải dữ liệu");

        JPanel pager = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        pager.add(txPrevBtn);
        pager.add(txNextBtn);
        pager.add(txStatusLabel);

        JPanel north = new JPanel(new GridLayout(0, 1, 2, 2));
        north.add(filters);
        north.add(actions);

        txModel = readOnlyModel(new Object[]{
                "Mã giao dịch", "Từ tài khoản", "Đến tài khoản", "Số tiền", "Loại",
                "Trạng thái", "Mô tả", "Thời gian"});
        txTable = createTable(txModel);
        txTable.getColumnModel().getColumn(5).setCellRenderer(new StatusRenderer());

        JPanel tablePanel = new JPanel(new BorderLayout(4, 4));
        tablePanel.add(new JScrollPane(txTable), BorderLayout.CENTER);
        tablePanel.add(pager, BorderLayout.SOUTH);

        panel.add(north, BorderLayout.NORTH);
        panel.add(tablePanel, BorderLayout.CENTER);
        return panel;
    }

    /** Tạo DTO truy vấn từ các trường lọc; trả null kèm thông báo nếu dữ liệu nhập sai. */
    private AdminTransactionQueryDTO buildTransactionQuery(int page) {
        AdminTransactionQueryDTO query = new AdminTransactionQueryDTO();
        query.setAccountId(emptyToNull(txAccountField.getText()));
        String type = (String) txTypeCombo.getSelectedItem();
        query.setTransactionType(ALL.equals(type) ? null : type);
        String status = (String) txStatusCombo.getSelectedItem();
        query.setStatus(ALL.equals(status) ? null : status);
        query.setKeyword(emptyToNull(txKeywordField.getText()));

        try {
            String from = txFromDateField.getText().trim();
            query.setFromDate(from.isEmpty() ? null : LocalDate.parse(from).atStartOfDay());
            String to = txToDateField.getText().trim();
            query.setToDate(to.isEmpty() ? null : LocalDate.parse(to).atTime(23, 59, 59));
        } catch (Exception e) {
            showError("Ngày phải có định dạng yyyy-MM-dd (ví dụ 2025-01-31)!");
            return null;
        }

        query.setMinAmount(parseDecimalOrNull(txMinAmountField.getText()));
        query.setMaxAmount(parseDecimalOrNull(txMaxAmountField.getText()));
        query.setPage(Math.max(1, page));
        query.setPageSize((Integer) txPageSizeCombo.getSelectedItem());
        return query;
    }

    private void loadTransactions(int page) {
        AdminTransactionQueryDTO query = buildTransactionQuery(page);
        if (query == null) {
            return;
        }
        int targetPage = query.getPage();
        runAsync("Đang tải danh sách giao dịch (trang " + targetPage + ")...",
                () -> client.transactionList(query),
                response -> {
                    txPage = targetPage;
                    txPageRows = AdminClient.parseMapList(response.getData());
                    txModel.setRowCount(0);
                    for (Map<String, String> row : txPageRows) {
                        txModel.addRow(new Object[]{
                                v(row, "transactionId"), v(row, "fromAccount"), v(row, "toAccount"),
                                v(row, "amount"), v(row, "transactionType"), v(row, "status"),
                                v(row, "description"), v(row, "createdAt")});
                    }
                    txStatusLabel.setText("Trang " + txPage + " — " + txPageRows.size() + " giao dịch");
                    txPrevBtn.setEnabled(txPage > 1);
                    txNextBtn.setEnabled(txPageRows.size() >= query.getPageSize());
                });
    }

    private void handleTransactionSummary() {
        AdminTransactionQueryDTO query = buildTransactionQuery(1);
        if (query == null) {
            return;
        }
        runAsync("Đang tính tổng hợp giao dịch...",
                () -> client.transactionSummary(query),
                response -> {
                    List<Map<String, String>> rows = AdminClient.parseMapList(response.getData());
                    if (rows.isEmpty()) {
                        showInfo("Không có dữ liệu tổng hợp.");
                        return;
                    }
                    DefaultTableModel model = readOnlyModel(new Object[]{"Chỉ số", "Giá trị"});
                    for (Map<String, String> row : rows) {
                        model.addRow(new Object[]{summaryLabel(v(row, "metric")), v(row, "value")});
                    }
                    JTable table = createTable(model);
                    JScrollPane scroll = new JScrollPane(table);
                    scroll.setPreferredSize(new Dimension(560, 240));
                    JOptionPane.showMessageDialog(this, scroll, "Tổng hợp giao dịch", JOptionPane.PLAIN_MESSAGE);
                });
    }

    private String summaryLabel(String metric) {
        if (metric == null) {
            return "";
        }
        return switch (metric) {
            case "totalTransactions" -> "Tổng số giao dịch";
            case "creditCount" -> "Số giao dịch ghi có";
            case "debitCount" -> "Số giao dịch ghi nợ";
            case "totalCreditAmount" -> "Tổng tiền vào";
            case "totalDebitAmount" -> "Tổng tiền ra";
            case "totalAmount" -> "Tổng giá trị";
            case "accountId" -> "Tài khoản lọc";
            case "fromDate" -> "Từ ngày";
            case "toDate" -> "Đến ngày";
            default -> metric;
        };
    }

    private void handleTransactionDetail() {
        int viewRow = txTable.getSelectedRow();
        if (viewRow < 0) {
            showInfo("Vui lòng chọn một giao dịch trong bảng trước!");
            return;
        }
        int modelRow = txTable.convertRowIndexToModel(viewRow);
        if (modelRow < 0 || modelRow >= txPageRows.size()) {
            showInfo("Không xác định được giao dịch đang chọn!");
            return;
        }
        Map<String, String> row = txPageRows.get(modelRow);
        String transactionId = v(row, "transactionId");
        String fromAccount = v(row, "fromAccount");
        AdminTransactionKeyDTO dto = new AdminTransactionKeyDTO(transactionId, fromAccount);

        runAsync("Đang tải chi tiết giao dịch " + transactionId + "...",
                () -> client.transactionGet(dto),
                response -> {
                    Map<String, String> detail = AdminClient.parseMap(response.getData());
                    if (detail.isEmpty()) {
                        detail = row;
                    }
                    showMapDetailDialog("Chi tiết giao dịch " + transactionId, detail, new String[][]{
                            {"Mã giao dịch", "transactionId"},
                            {"Từ tài khoản", "fromAccount"},
                            {"Đến tài khoản", "toAccount"},
                            {"Số tiền", "amount"},
                            {"Loại", "transactionType"},
                            {"Trạng thái", "status"},
                            {"Mô tả", "description"},
                            {"Thời gian", "createdAt"}});
                });
    }

    private void handleExportCsv() {
        if (txModel.getRowCount() == 0) {
            showInfo("Không có dữ liệu để xuất CSV!");
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Xuất danh sách giao dịch ra CSV");
        chooser.setSelectedFile(new File("transactions.csv"));
        chooser.setFileFilter(new FileNameExtensionFilter("CSV (*.csv)", "csv"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File file = chooser.getSelectedFile();
        if (!file.getName().toLowerCase().endsWith(".csv")) {
            file = new File(file.getAbsolutePath() + ".csv");
        }

        // Chụp dữ liệu trên EDT rồi ghi file ở thread nền.
        List<String> headers = new ArrayList<>();
        for (int c = 0; c < txModel.getColumnCount(); c++) {
            headers.add(String.valueOf(txModel.getColumnName(c)));
        }
        List<List<String>> rows = new ArrayList<>();
        for (int r = 0; r < txModel.getRowCount(); r++) {
            List<String> row = new ArrayList<>();
            for (int c = 0; c < txModel.getColumnCount(); c++) {
                Object value = txModel.getValueAt(r, c);
                row.add(value == null ? "" : String.valueOf(value));
            }
            rows.add(row);
        }

        final File targetFile = file;
        setStatus("Đang xuất CSV ra " + targetFile.getAbsolutePath() + "...");
        new Thread(() -> {
            try (BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(targetFile), StandardCharsets.UTF_8))) {
                writer.write('\ufeff');
                writer.write(joinCsvRow(headers));
                writer.newLine();
                for (List<String> row : rows) {
                    writer.write(joinCsvRow(row));
                    writer.newLine();
                }
                SwingUtilities.invokeLater(() -> {
                    setStatus("Đã xuất CSV: " + targetFile.getAbsolutePath());
                    showInfo("Đã xuất " + rows.size() + " giao dịch ra:\n" + targetFile.getAbsolutePath());
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    setStatus("Xuất CSV thất bại");
                    showError("Không thể ghi file CSV: " + ex.getMessage());
                });
            }
        }, "admin-csv-export").start();
    }

    private String joinCsvRow(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(csvEscape(values.get(i)));
        }
        return sb.toString();
    }

    private String csvEscape(String value) {
        if (value == null) {
            return "";
        }
        boolean needQuotes = value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r");
        String escaped = value.replace("\"", "\"\"");
        return needQuotes ? "\"" + escaped + "\"" : escaped;
    }

    // ==================================================================
    //  Logs
    // ==================================================================

    private JPanel createLogsPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JTabbedPane inner = new JTabbedPane();
        inner.setFont(FONT_PLAIN);
        inner.addTab("Access Logs (truy cập hệ thống)", createAccessLogPanel());
        inner.addTab("Admin Audit Logs (thao tác quản trị)", createAuditLogPanel());
        panel.add(inner, BorderLayout.CENTER);
        return panel;
    }

    private JPanel createAccessLogPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        filters.add(new JLabel("Số dòng tối đa:"));
        accessLogLimitField = new JTextField("100", 6);
        filters.add(accessLogLimitField);

        filters.add(new JLabel("Command:"));
        accessLogCommandCombo = new JComboBox<>(new String[]{
                ALL, "LOGIN", "REGISTER", "LOGOUT", "TRANSFER", "CHECK_ACCOUNT", "GET_TRANSACTIONS", "PING",
                "ADMIN_LOGIN", "ADMIN_ACCOUNT_CREATE", "ADMIN_ACCOUNT_STATUS", "ADMIN_TX_LIST"});
        filters.add(accessLogCommandCombo);

        filters.add(new JLabel("Trạng thái:"));
        accessLogStatusCombo = new JComboBox<>(new String[]{ALL, "SUCCESS", "FAILED", "ERROR"});
        filters.add(accessLogStatusCombo);

        filters.add(new JLabel("Từ khóa:"));
        accessLogKeywordField = new JTextField(14);
        filters.add(accessLogKeywordField);

        JButton loadBtn = new JButton("Tải nhật ký");
        loadBtn.addActionListener(e -> loadAccessLogs());
        filters.add(loadBtn);

        accessLogStatusLabel = new JLabel("Chưa tải dữ liệu");
        filters.add(accessLogStatusLabel);

        accessLogModel = new DefaultTableModel();
        accessLogTable = createTable(accessLogModel);
        accessLogTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        accessLogTable.getTableHeader().setReorderingAllowed(false);

        panel.add(filters, BorderLayout.NORTH);
        panel.add(new JScrollPane(accessLogTable), BorderLayout.CENTER);
        return panel;
    }

    private JPanel createAuditLogPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        filters.add(new JLabel("Số dòng tối đa:"));
        auditLogLimitField = new JTextField("100", 6);
        filters.add(auditLogLimitField);

        filters.add(new JLabel("Từ khóa:"));
        auditLogKeywordField = new JTextField(16);
        filters.add(auditLogKeywordField);

        JButton loadBtn = new JButton("Tải nhật ký");
        loadBtn.addActionListener(e -> loadAuditLogs());
        filters.add(loadBtn);

        auditLogStatusLabel = new JLabel("Chưa tải dữ liệu");
        filters.add(auditLogStatusLabel);

        auditLogModel = new DefaultTableModel();
        auditLogTable = createTable(auditLogModel);
        auditLogTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        auditLogTable.getTableHeader().setReorderingAllowed(false);

        panel.add(filters, BorderLayout.NORTH);
        panel.add(new JScrollPane(auditLogTable), BorderLayout.CENTER);
        return panel;
    }

    private void loadAccessLogs() {
        AdminAccessLogQueryDTO query = new AdminAccessLogQueryDTO();
        query.setLimit(parseLimit(accessLogLimitField.getText(), 100));
        String command = (String) accessLogCommandCombo.getSelectedItem();
        query.setCommand(ALL.equals(command) ? null : command);
        String status = (String) accessLogStatusCombo.getSelectedItem();
        query.setStatus(ALL.equals(status) ? null : status);
        query.setKeyword(emptyToNull(accessLogKeywordField.getText()));

        runAsync("Đang tải access logs...",
                () -> client.accessLogList(query),
                response -> {
                    List<Map<String, String>> rows = AdminClient.parseMapList(response.getData());
                    fillDynamicTable(accessLogModel, accessLogTable, rows, ACCESS_LOG_PREFERRED);
                    accessLogStatusLabel.setText(rows.size() + " dòng — lúc " + TIME_FMT.format(LocalDateTime.now()));
                });
    }

    private void loadAuditLogs() {
        AdminAccessLogQueryDTO query = new AdminAccessLogQueryDTO();
        query.setLimit(parseLimit(auditLogLimitField.getText(), 100));
        query.setKeyword(emptyToNull(auditLogKeywordField.getText()));

        runAsync("Đang tải admin audit logs...",
                () -> client.auditLogList(query),
                response -> {
                    List<Map<String, String>> rows = AdminClient.parseMapList(response.getData());
                    fillDynamicTable(auditLogModel, auditLogTable, rows, AUDIT_LOG_PREFERRED);
                    auditLogStatusLabel.setText(rows.size() + " dòng — lúc " + TIME_FMT.format(LocalDateTime.now()));
                });
    }

    /**
     * Đổ dữ liệu vào bảng có cột động: ưu tiên thứ tự cột trong {@code preferred}, sau đó bổ sung
     * các khóa khác xuất hiện trong dữ liệu (hỗ trợ cả snake_case và camelCase).
     */
    private void fillDynamicTable(DefaultTableModel model, JTable table,
                                  List<Map<String, String>> rows, List<String> preferred) {
        List<String> columns = new ArrayList<>();
        for (String key : preferred) {
            for (Map<String, String> row : rows) {
                if (row.containsKey(key)) {
                    columns.add(key);
                    break;
                }
            }
        }
        for (Map<String, String> row : rows) {
            for (String key : row.keySet()) {
                if (!columns.contains(key)) {
                    columns.add(key);
                }
            }
        }
        if (columns.isEmpty()) {
            columns.addAll(preferred);
        }

        model.setColumnIdentifiers(columns.toArray());
        model.setRowCount(0);
        for (Map<String, String> row : rows) {
            Object[] values = new Object[columns.size()];
            for (int i = 0; i < columns.size(); i++) {
                values[i] = v(row, columns.get(i));
            }
            model.addRow(values);
        }

        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for (int i = 0; i < table.getColumnModel().getColumnCount(); i++) {
            String name = columns.get(i);
            int width = 150;
            if ("message".equals(name) || "detail".equals(name)) {
                width = 340;
            } else if ("created_at".equals(name) || "endpoint".equals(name)) {
                width = 180;
            } else if ("command".equals(name) || "action".equals(name) || "target".equals(name)) {
                width = 150;
            } else if ("client_ip".equals(name) || "server_node".equals(name)
                    || "routing_key".equals(name) || "admin_username".equals(name)) {
                width = 130;
            } else if ("log_id".equals(name) || "admin_id".equals(name)) {
                width = 260;
            }
            table.getColumnModel().getColumn(i).setPreferredWidth(width);
        }
    }

    // ==================================================================
    //  Cluster & Sync
    // ==================================================================

    private JPanel createClusterPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        JButton refreshBtn = new JButton("Kiểm tra trạng thái node");
        refreshBtn.addActionListener(e -> loadClusterStatus());
        JButton startBtn = new JButton("Start container");
        startBtn.addActionListener(e -> handleContainerAction("start"));
        JButton stopBtn = new JButton("Stop container");
        stopBtn.addActionListener(e -> handleContainerAction("stop"));
        JButton restartBtn = new JButton("Restart container");
        restartBtn.addActionListener(e -> handleContainerAction("restart"));
        JButton reconcileBtn = new JButton("Kiểm tra đồng bộ (Reconcile)");
        reconcileBtn.addActionListener(e -> handleSyncReconcile());

        clusterStatusLabel = new JLabel("Chưa tải dữ liệu");
        clusterStatusLabel.setFont(FONT_PLAIN);
        clusterStatusLabel.setForeground(COLOR_MUTED);

        topBar.add(refreshBtn);
        topBar.add(startBtn);
        topBar.add(stopBtn);
        topBar.add(restartBtn);
        topBar.add(reconcileBtn);
        topBar.add(clusterStatusLabel);

        clusterModel = readOnlyModel(new Object[]{"Node", "Vai trò", "Endpoint", "Trạng thái", "Container"});
        clusterTable = createTable(clusterModel);
        clusterTable.getColumnModel().getColumn(3).setCellRenderer(new StatusRenderer());

        clusterLogArea = new JTextArea(8, 40);
        clusterLogArea.setEditable(false);
        clusterLogArea.setFont(new Font("Consolas", Font.PLAIN, 12));
        clusterLogArea.setBackground(new Color(248, 248, 248));
        JPanel logPanel = new JPanel(new BorderLayout());
        logPanel.setBorder(BorderFactory.createTitledBorder("Nhật ký thao tác cluster / đồng bộ"));
        logPanel.add(new JScrollPane(clusterLogArea), BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(clusterTable), logPanel);
        split.setResizeWeight(0.6);

        panel.add(topBar, BorderLayout.NORTH);
        panel.add(split, BorderLayout.CENTER);
        return panel;
    }

    private void loadClusterStatus() {
        runAsync("Đang kiểm tra trạng thái các node (TCP probe)...",
                () -> client.clusterStatus(),
                response -> {
                    List<Map<String, String>> rows = AdminClient.parseMapList(response.getData());
                    clusterModel.setRowCount(0);
                    int online = 0;
                    for (Map<String, String> row : rows) {
                        String state = v(row, "status");
                        if ("ONLINE".equalsIgnoreCase(state)) {
                            online++;
                        }
                        clusterModel.addRow(new Object[]{
                                v(row, "node"), v(row, "role"), v(row, "endpoint"), state,
                                v(row, "container")});
                    }
                    clusterStatusLabel.setText(online + "/" + rows.size() + " node ONLINE — lúc "
                            + TIME_FMT.format(LocalDateTime.now()));
                });
    }

    private void handleContainerAction(String action) {
        int viewRow = clusterTable.getSelectedRow();
        if (viewRow < 0) {
            showInfo("Vui lòng chọn một node (container DB) trong bảng trước!");
            return;
        }
        int modelRow = clusterTable.convertRowIndexToModel(viewRow);
        String node = String.valueOf(clusterModel.getValueAt(modelRow, 0));
        Object containerCell = clusterModel.getValueAt(modelRow, 4);
        // Ưu tiên tên container do admin server trả về (ADMIN_CLUSTER_STATUS có khóa "container").
        String container = containerCell == null ? null : String.valueOf(containerCell).trim();
        if (container == null || container.isEmpty() || "null".equalsIgnoreCase(container)) {
            container = containerForNode(node);
        }
        if (container == null) {
            showInfo("Chỉ hỗ trợ start/stop/restart 5 container DB (coordinator, worker 1/2 và standby).\n"
                    + "Bank server / load balancer được quản lý bằng tiến trình khởi chạy.");
            return;
        }
        final String containerName = container;
        if (!confirmYes("Thực hiện " + action.toUpperCase() + " trên container " + containerName + "?")) {
            return;
        }
        clusterLogArea.append("[" + TIME_FMT.format(LocalDateTime.now()) + "] " + action.toUpperCase()
                + " -> " + containerName + " (" + node + ")\n");
        runAsync("Đang " + action + " container " + containerName + "...",
                () -> client.containerAction(new AdminContainerActionDTO(containerName, action)),
                response -> {
                    String message = response.getMessage() != null ? response.getMessage() : "(không có message)";
                    clusterLogArea.append("    " + message + "\n");
                    showInfo(message);
                    loadClusterStatus();
                });
    }

    private String containerForNode(String node) {
        if (node == null) {
            return null;
        }
        String key = node.trim().toUpperCase();
        String mapped = NODE_TO_CONTAINER.get(key);
        if (mapped != null) {
            return mapped;
        }
        if (key.contains("COORDINATOR")) {
            return "citus_coordinator";
        }
        boolean standby = key.contains("STANDBY");
        if (key.contains("WORKER_1") || key.contains("WORKER 1") || key.contains("WORKER1")) {
            return standby ? "citus_worker_1_standby" : "citus_worker_1";
        }
        if (key.contains("WORKER_2") || key.contains("WORKER 2") || key.contains("WORKER2")) {
            return standby ? "citus_worker_2_standby" : "citus_worker_2";
        }
        return null;
    }

    private void handleSyncReconcile() {
        if (!confirmYes("Đối soát toàn bộ tài khoản giữa coordinator và các node standby?")) {
            return;
        }
        clusterLogArea.append("[" + TIME_FMT.format(LocalDateTime.now()) + "] Bắt đầu đối soát đồng bộ...\n");
        runAsync("Đang đối soát đồng bộ coordinator ↔ standby...",
                () -> client.syncReconcile(),
                response -> {
                    List<Map<String, String>> rows = AdminClient.parseMapList(response.getData());
                    DefaultTableModel model = readOnlyModel(new Object[]{
                            "Node", "Cluster", "Đã kiểm", "Thiếu", "Đã cập nhật", "Lệch", "Trạng thái", "Chi tiết"});
                    for (Map<String, String> row : rows) {
                        model.addRow(new Object[]{
                                v(row, "node"), v(row, "cluster"), v(row, "checked"), v(row, "missing"),
                                v(row, "updated"), v(row, "mismatched"), v(row, "status"), v(row, "detail")});
                        clusterLogArea.append("    • " + v(row, "node") + " / " + v(row, "cluster")
                                + " — checked=" + v(row, "checked") + ", missing=" + v(row, "missing")
                                + ", updated=" + v(row, "updated") + ", mismatched=" + v(row, "mismatched")
                                + ", status=" + v(row, "status") + "\n");
                    }
                    JTable table = createTable(model);
                    JScrollPane scroll = new JScrollPane(table);
                    scroll.setPreferredSize(new Dimension(980, 240));
                    JOptionPane.showMessageDialog(this, scroll, "Kết quả kiểm tra đồng bộ (ADMIN_SYNC_RECONCILE)",
                            JOptionPane.PLAIN_MESSAGE);
                    clusterLogArea.append("[" + TIME_FMT.format(LocalDateTime.now())
                            + "] Đối soát xong — " + rows.size() + " node.\n");
                });
    }

    // ==================================================================
    //  Data Inspector
    // ==================================================================

    private JPanel createInspectorPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel controlBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        controlBar.add(new JLabel("Chọn node:"));
        inspectorNodeCombo = new JComboBox<>(INSPECTOR_NODES.toArray(new String[0]));
        controlBar.add(inspectorNodeCombo);

        controlBar.add(new JLabel("Chọn bảng:"));
        inspectorTableCombo = new JComboBox<>(INSPECTOR_TABLES.toArray(new String[0]));
        controlBar.add(inspectorTableCombo);

        controlBar.add(new JLabel("Bảng tùy chọn:"));
        inspectorCustomField = new JTextField(14);
        inspectorCustomField.setEnabled(false);
        controlBar.add(inspectorCustomField);

        inspectorTableCombo.addActionListener(e -> {
            boolean custom = "[Bảng tùy chọn]".equals(inspectorTableCombo.getSelectedItem());
            inspectorCustomField.setEnabled(custom);
        });

        JButton loadBtn = new JButton("Tải dữ liệu");
        loadBtn.addActionListener(e -> loadInspectorData());
        controlBar.add(loadBtn);

        inspectorStatusLabel = new JLabel("Chọn node + bảng rồi bấm Tải dữ liệu");
        inspectorStatusLabel.setFont(FONT_PLAIN);
        inspectorStatusLabel.setForeground(COLOR_MUTED);
        controlBar.add(inspectorStatusLabel);

        inspectorModel = new DefaultTableModel();
        inspectorTable = createTable(inspectorModel);
        inspectorTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);

        panel.add(controlBar, BorderLayout.NORTH);
        panel.add(new JScrollPane(inspectorTable), BorderLayout.CENTER);
        return panel;
    }

    private void loadInspectorData() {
        String nodeKey = inspectorNodeKey();
        String tableName;
        String selected = (String) inspectorTableCombo.getSelectedItem();
        if ("[Bảng tùy chọn]".equals(selected)) {
            tableName = inspectorCustomField.getText().trim();
        } else {
            tableName = selected != null ? selected.trim() : "";
        }
        if (tableName.isEmpty()) {
            showError("Vui lòng nhập tên bảng cần xem!");
            return;
        }
        if (!tableName.matches("^[a-zA-Z0-9_]{1,64}$")) {
            showError("Tên bảng chỉ được chứa chữ, số và dấu gạch dưới!");
            return;
        }

        inspectorStatusLabel.setText("Đang tải " + tableName + " từ " + nodeKey + "...");
        AdminTableQueryDTO dto = new AdminTableQueryDTO(nodeKey, tableName);
        runAsync("Đang tải bảng " + tableName + " từ " + nodeKey + "...",
                () -> client.tableRecords(dto),
                response -> {
                    AdminDataJson.TableData tableData = AdminDataJson.parseTableJson(response.getData());
                    Vector<String> columns = new Vector<>(tableData.getColumns());
                    Vector<Vector<Object>> rows = new Vector<>();
                    for (List<String> row : tableData.getRows()) {
                        rows.add(new Vector<Object>(row));
                    }
                    if (columns.isEmpty()) {
                        inspectorModel.setRowCount(0);
                        inspectorModel.setColumnCount(0);
                        inspectorStatusLabel.setText("Bảng " + tableName + " không có cột/dữ liệu trả về");
                        return;
                    }
                    inspectorModel.setDataVector(rows, columns);
                    inspectorTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
                    for (int i = 0; i < inspectorTable.getColumnModel().getColumnCount(); i++) {
                        String name = columns.get(i);
                        int width = 160;
                        if (name.contains("password") || name.contains("pin") || "payload".equals(name)
                                || "detail".equals(name) || "description".equals(name)) {
                            width = 320;
                        } else if (name.contains("created") || name.contains("_at") || "createdAt".equals(name)) {
                            width = 180;
                        } else if ("account_id".equals(name) || "accountId".equals(name)
                                || "transaction_id".equals(name) || "transactionId".equals(name)
                                || "sync_id".equals(name) || "log_id".equals(name)
                                || "admin_id".equals(name) || "adminId".equals(name)) {
                            width = 280;
                        }
                        inspectorTable.getColumnModel().getColumn(i).setPreferredWidth(width);
                    }
                    inspectorStatusLabel.setText("Đã tải " + rows.size() + " dòng × " + columns.size()
                            + " cột từ " + nodeKey + " -> " + tableName);
                });
    }

    private String inspectorNodeKey() {
        String selected = String.valueOf(inspectorNodeCombo.getSelectedItem());
        if (selected.startsWith("WORKER_1_PRIMARY")) {
            return "WORKER_1_PRIMARY";
        }
        if (selected.startsWith("WORKER_1_STANDBY")) {
            return "WORKER_1_STANDBY";
        }
        if (selected.startsWith("WORKER_2_PRIMARY")) {
            return "WORKER_2_PRIMARY";
        }
        if (selected.startsWith("WORKER_2_STANDBY")) {
            return "WORKER_2_STANDBY";
        }
        return "COORDINATOR";
    }

    // ==================================================================
    //  Admin Users
    // ==================================================================

    private JPanel createUsersPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        JButton refreshBtn = new JButton("Tải lại danh sách");
        refreshBtn.addActionListener(e -> loadAdminUsers());
        JButton createBtn = new JButton("Tạo quản trị viên");
        createBtn.addActionListener(e -> handleCreateAdminUser());
        JButton lockBtn = new JButton("Khóa tài khoản");
        lockBtn.addActionListener(e -> handleAdminUserStatus("LOCKED"));
        JButton unlockBtn = new JButton("Mở khóa tài khoản");
        unlockBtn.addActionListener(e -> handleAdminUserStatus("ACTIVE"));

        userStatusLabel = new JLabel("Chưa tải dữ liệu");
        userStatusLabel.setFont(FONT_PLAIN);
        userStatusLabel.setForeground(COLOR_MUTED);

        topBar.add(refreshBtn);
        topBar.add(createBtn);
        topBar.add(lockBtn);
        topBar.add(unlockBtn);
        topBar.add(userStatusLabel);

        userModel = readOnlyModel(new Object[]{
                "Admin ID", "Tên đăng nhập", "Họ tên", "Vai trò", "Trạng thái", "Tạo lúc", "Đăng nhập cuối"});
        userTable = createTable(userModel);
        userTable.getColumnModel().getColumn(4).setCellRenderer(new StatusRenderer());

        panel.add(topBar, BorderLayout.NORTH);
        panel.add(new JScrollPane(userTable), BorderLayout.CENTER);
        return panel;
    }

    private void loadAdminUsers() {
        runAsync("Đang tải danh sách quản trị viên...",
                () -> client.adminUserList(),
                response -> {
                    List<Map<String, String>> rows = AdminClient.parseMapList(response.getData());
                    userModel.setRowCount(0);
                    for (Map<String, String> row : rows) {
                        userModel.addRow(new Object[]{
                                v(row, "adminId"), v(row, "username"), v(row, "fullName"), v(row, "role"),
                                v(row, "status"), v(row, "createdAt"), v(row, "lastLoginAt")});
                    }
                    userStatusLabel.setText(rows.size() + " tài khoản quản trị");
                });
    }

    private void handleCreateAdminUser() {
        JTextField usernameField = new JTextField();
        JPasswordField passwordField = new JPasswordField();
        JTextField fullNameField = new JTextField();
        JComboBox<String> roleCombo = new JComboBox<>(new String[]{"ADMIN", "OPERATOR", "VIEWER"});

        JPanel form = new JPanel(new GridLayout(0, 2, 8, 8));
        form.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        form.add(new JLabel("Tên đăng nhập (3-64 ký tự):"));
        form.add(usernameField);
        form.add(new JLabel("Mật khẩu (>= 6 ký tự):"));
        form.add(passwordField);
        form.add(new JLabel("Họ và tên:"));
        form.add(fullNameField);
        form.add(new JLabel("Vai trò:"));
        form.add(roleCombo);

        int choice = JOptionPane.showConfirmDialog(this, form, "Tạo tài khoản quản trị viên",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }

        AdminCreateUserDTO dto = new AdminCreateUserDTO();
        dto.setUsername(usernameField.getText().trim());
        dto.setPassword(new String(passwordField.getPassword()));
        dto.setFullName(fullNameField.getText().trim());
        dto.setRole((String) roleCombo.getSelectedItem());

        runAsync("Đang tạo quản trị viên " + dto.getUsername() + "...",
                () -> client.adminUserCreate(dto),
                response -> {
                    handleWriteResult(response, "Tạo quản trị viên " + dto.getUsername());
                    loadAdminUsers();
                });
    }

    private void handleAdminUserStatus(String status) {
        int viewRow = userTable.getSelectedRow();
        if (viewRow < 0) {
            showInfo("Vui lòng chọn một tài khoản quản trị trong bảng trước!");
            return;
        }
        int modelRow = userTable.convertRowIndexToModel(viewRow);
        String adminId = String.valueOf(userModel.getValueAt(modelRow, 0));
        String username = String.valueOf(userModel.getValueAt(modelRow, 1));
        String label = "LOCKED".equals(status) ? "khóa" : "mở khóa";
        if (!confirmYes("Bạn có chắc muốn " + label + " tài khoản quản trị " + username + "?")) {
            return;
        }
        runAsync("Đang " + label + " tài khoản quản trị " + username + "...",
                () -> client.adminUserStatus(adminId, status),
                response -> {
                    handleWriteResult(response, "Đổi trạng thái quản trị viên " + username + " -> " + status);
                    loadAdminUsers();
                });
    }

    // ==================================================================
    //  Kết quả ghi + đồng bộ
    // ==================================================================

    /**
     * Hiển thị kết quả 1 lệnh ghi: message nghiệp vụ + danh sách bản đồng bộ (node/cluster/status/detail).
     */
    private void handleWriteResult(Response response, String title) {
        String message = response.getMessage() != null ? response.getMessage() : "(không có message)";
        List<Map<String, String>> syncRows = AdminClient.parseMapList(response.getData());

        String time = TIME_FMT.format(LocalDateTime.now());
        StringBuilder log = new StringBuilder();
        log.append("[").append(time).append("] ").append(title).append(" — ").append(message).append('\n');
        if (syncRows.isEmpty()) {
            log.append("    (Không có bản đồng bộ trả về — có thể db.replication.enabled=false)\n");
        } else {
            for (Map<String, String> row : syncRows) {
                log.append("    • ").append(v(row, "node")).append(" / ").append(v(row, "cluster"))
                        .append(" : ").append(v(row, "status"));
                String detail = v(row, "detail");
                if (!detail.isEmpty()) {
                    log.append(" — ").append(detail);
                }
                log.append('\n');
            }
        }
        if (syncLogArea != null) {
            syncLogArea.append(log.toString());
            syncLogArea.setCaretPosition(syncLogArea.getDocument().getLength());
        }

        if (syncRows.isEmpty()) {
            showInfo(message);
            return;
        }

        DefaultTableModel model = readOnlyModel(new Object[]{"Node", "Cluster", "Trạng thái", "Chi tiết"});
        for (Map<String, String> row : syncRows) {
            model.addRow(new Object[]{v(row, "node"), v(row, "cluster"), v(row, "status"), v(row, "detail")});
        }
        JTable table = createTable(model);
        table.getColumnModel().getColumn(2).setCellRenderer(new StatusRenderer());
        table.getColumnModel().getColumn(2).setPreferredWidth(110);
        table.getColumnModel().getColumn(3).setPreferredWidth(380);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(620, 160));

        JPanel content = new JPanel(new BorderLayout(6, 6));
        JLabel messageLabel = new JLabel("<html>" + escapeHtml(message) + "</html>");
        messageLabel.setFont(FONT_PLAIN);
        content.add(messageLabel, BorderLayout.NORTH);
        content.add(scroll, BorderLayout.CENTER);

        JOptionPane.showMessageDialog(this, content, title + " — kết quả đồng bộ", JOptionPane.INFORMATION_MESSAGE);
    }

    // ==================================================================
    //  Đổi mật khẩu / đăng xuất / thoát
    // ==================================================================

    private void handleChangePassword() {
        JPasswordField oldField = new JPasswordField();
        JPasswordField newField = new JPasswordField();
        JPasswordField confirmField = new JPasswordField();

        JPanel form = new JPanel(new GridLayout(0, 2, 8, 8));
        form.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        form.add(new JLabel("Mật khẩu hiện tại:"));
        form.add(oldField);
        form.add(new JLabel("Mật khẩu mới (>= 6 ký tự):"));
        form.add(newField);
        form.add(new JLabel("Nhập lại mật khẩu mới:"));
        form.add(confirmField);

        int choice = JOptionPane.showConfirmDialog(this, form, "Đổi mật khẩu quản trị",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) {
            return;
        }

        String oldPassword = new String(oldField.getPassword());
        String newPassword = new String(newField.getPassword());
        String confirmPassword = new String(confirmField.getPassword());

        if (oldPassword.isEmpty()) {
            showError("Vui lòng nhập mật khẩu hiện tại!");
            return;
        }
        if (newPassword.length() < 6) {
            showError("Mật khẩu mới phải có ít nhất 6 ký tự!");
            return;
        }
        if (!newPassword.equals(confirmPassword)) {
            showError("Mật khẩu mới và phần nhập lại không khớp!");
            return;
        }
        if (newPassword.equals(oldPassword)) {
            showError("Mật khẩu mới phải khác mật khẩu hiện tại!");
            return;
        }

        runAsync("Đang đổi mật khẩu quản trị...",
                () -> client.changePassword(oldPassword, newPassword),
                response -> showInfo(response.getMessage() != null ? response.getMessage() : "Đổi mật khẩu thành công!"));
    }

    private void handleLogout() {
        if (!confirmYes("Bạn có chắc muốn đăng xuất khỏi admin console?")) {
            return;
        }
        runAsync("Đang đăng xuất...",
                () -> client.logout(),
                response -> {
                    showInfo("Đã đăng xuất. Chương trình sẽ đóng.");
                    dispose();
                    System.exit(0);
                });
    }

    private void handleExit() {
        if (!confirmYes("Thoát chương trình quản trị?")) {
            return;
        }
        try {
            if (client.hasToken()) {
                new Thread(() -> client.logout(), "admin-logout-on-exit").start();
            }
            client.closeConnection();
        } catch (Exception ignored) {
            // Thoát chương trình không phụ thuộc vào việc logout thành công.
        }
        dispose();
        System.exit(0);
    }

    private void showAbout() {
        String message = """
                <html><b>Admin Console — Hệ thống ngân hàng phân tán</b><br><br>
                Console Swing quản trị module <b>admin-server</b>.<br>
                Mọi thao tác đi qua TCP tới admin server: <b>%s</b> (không truy cập DB trực tiếp).<br>
                Đăng nhập: ADMIN_LOGIN · Phiên dùng token tự gắn vào request.<br><br>
                Chức năng: Dashboard, Accounts, Transactions, Logs, Cluster &amp; Sync,<br>
                Data Inspector, Admin Users. Mọi thao tác ghi đều hiển thị kết quả đồng bộ standby.
                </html>""".formatted(client.getEndpoint());
        JOptionPane.showMessageDialog(this, message, "Giới thiệu", JOptionPane.INFORMATION_MESSAGE);
    }

    // ==================================================================
    //  Làm mới
    // ==================================================================

    private void refreshAll() {
        loadDashboard();
        loadAccounts(1);
        loadTransactions(1);
        loadAccessLogs();
        loadAuditLogs();
        loadClusterStatus();
        loadAdminUsers();
    }

    private void refreshCurrentTab() {
        if (tabs == null) {
            return;
        }
        switch (tabs.getSelectedIndex()) {
            case 0 -> loadDashboard();
            case 1 -> loadAccounts(accountPage);
            case 2 -> loadTransactions(txPage);
            case 3 -> {
                loadAccessLogs();
                loadAuditLogs();
            }
            case 4 -> loadClusterStatus();
            case 5 -> loadInspectorData();
            case 6 -> loadAdminUsers();
            default -> {
            }
        }
    }

    // ==================================================================
    //  Helpers dùng chung
    // ==================================================================

    private void runAsync(String busyMessage, Supplier<Response> call, Consumer<Response> onSuccess) {
        setStatus("⏳ " + busyMessage);
        new Thread(() -> {
            Response response;
            try {
                response = call.get();
            } catch (Exception ex) {
                response = Response.error(null, Status.INTERNAL_ERROR,
                        "Lỗi khi gọi admin server: " + ex.getMessage());
            }
            final Response result = response;
            SwingUtilities.invokeLater(() -> {
                if (result == null) {
                    setStatus("Không nhận được phản hồi từ admin server");
                    showError("Không nhận được phản hồi từ admin server!");
                    return;
                }
                if (result.getStatus() != Status.SUCCESS) {
                    String message = result.getMessage() != null
                            ? result.getMessage()
                            : ("Thao tác thất bại (" + result.getStatus() + ")");
                    setStatus("❌ " + message);
                    showError(message);
                    return;
                }
                setStatus("✅ " + (result.getMessage() != null ? result.getMessage() : "Thành công"));
                try {
                    onSuccess.accept(result);
                } catch (Exception ex) {
                    showError("Lỗi xử lý dữ liệu trả về: " + ex.getMessage());
                }
            });
        }, "admin-api-call").start();
    }

    private DefaultTableModel readOnlyModel(Object[] columns) {
        return new DefaultTableModel(columns, 0) {
            private static final long serialVersionUID = 1L;

            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    }

    private JTable createTable(DefaultTableModel model) {
        JTable table = new JTable(model);
        table.setRowHeight(24);
        table.setFont(FONT_PLAIN);
        table.getTableHeader().setFont(FONT_BOLD);
        table.setAutoCreateRowSorter(false);
        return table;
    }

    private void showMapDetailDialog(String title, Map<String, String> data, String[][] fields) {
        JPanel panel = new JPanel(new GridLayout(0, 2, 10, 6));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        for (String[] field : fields) {
            JLabel keyLabel = new JLabel(field[0] + ":");
            keyLabel.setFont(FONT_BOLD);
            panel.add(keyLabel);
            JLabel valueLabel = new JLabel(v(data, field[1]));
            valueLabel.setFont(FONT_PLAIN);
            panel.add(valueLabel);
        }
        JScrollPane scroll = new JScrollPane(panel);
        scroll.setPreferredSize(new Dimension(560, 340));
        scroll.setBorder(BorderFactory.createEmptyBorder());
        JOptionPane.showMessageDialog(this, scroll, title, JOptionPane.INFORMATION_MESSAGE);
    }

    private void setStatus(String text) {
        if (statusLabel != null) {
            statusLabel.setText(text);
        }
    }

    private void showError(String message) {
        JOptionPane.showMessageDialog(this, message, "Lỗi", JOptionPane.ERROR_MESSAGE);
    }

    private void showInfo(String message) {
        JOptionPane.showMessageDialog(this, message, "Thông báo", JOptionPane.INFORMATION_MESSAGE);
    }

    private boolean confirmYes(String message) {
        return JOptionPane.showConfirmDialog(this, message, "Xác nhận",
                JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE) == JOptionPane.YES_OPTION;
    }

    private static String v(Map<String, String> map, String key) {
        if (map == null) {
            return "";
        }
        String value = map.get(key);
        return value == null ? "" : value;
    }

    private static String emptyToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static BigDecimal parseDecimalOrNull(String value) {
        String trimmed = emptyToNull(value);
        if (trimmed == null) {
            return null;
        }
        try {
            return new BigDecimal(trimmed);
        } catch (Exception e) {
            return null;
        }
    }

    private static int parseLimit(String value, int fallback) {
        try {
            int limit = Integer.parseInt(value == null ? "" : value.trim());
            if (limit < 1) {
                return fallback;
            }
            return Math.min(limit, 1000);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Renderer tô màu cột trạng thái: ONLINE/ACTIVE/SUCCESS xanh, OFFLINE/LOCKED/FAILED đỏ. */
    private static final class StatusRenderer extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            Component component = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            if (!isSelected) {
                String text = value == null ? "" : String.valueOf(value).trim().toUpperCase();
                if ("ONLINE".equals(text) || "ACTIVE".equals(text) || "SUCCESS".equals(text)
                        || "APPLIED".equals(text)) {
                    component.setForeground(COLOR_OK);
                } else if ("OFFLINE".equals(text) || "LOCKED".equals(text) || "FAILED".equals(text)
                        || "PENDING".equals(text)) {
                    component.setForeground(COLOR_ERROR);
                } else {
                    component.setForeground(table.getForeground());
                }
            }
            return component;
        }
    }
}
