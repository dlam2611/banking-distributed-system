package admin;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Vector;

public class AdminFrame extends JFrame {

    private final AdminService adminService;

    private DefaultTableModel trafficModel;
    private JTable trafficTable;
    private JLabel trafficStatusLabel;
    private Timer autoRefreshTimer;

    private JComboBox<String> nodeSelector;
    private JComboBox<String> tableSelector;
    private JTextField customTableField;
    private JTable inspectorTable;
    private DefaultTableModel inspectorModel;
    private JLabel inspectorStatusLabel;

    private DefaultTableModel clusterModel;
    private JTable clusterTable;
    private JTextArea clusterLogArea;

    private DefaultTableModel accountModel;
    private JTable accountTable;
    private JTextField newAccIdField;
    private JTextField newAccNameField;
    private JTextField newAccCccdField;
    private JTextField newAccPhoneField;
    private JPasswordField newAccPassField;
    private JTextField newAccPinField;
    private JTextField newAccBalanceField;
    private JLabel accountStatusLabel;

    public AdminFrame() {
        this.adminService = new AdminService();

        setTitle("Distributed Banking System - Administration & Monitoring Console");
        setSize(1200, 750);
        setMinimumSize(new Dimension(1000, 650));
        setLocationRelativeTo(null);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

        initUI();
    }

    private void initUI() {
        JTabbedPane tabbedPane = new JTabbedPane();
        tabbedPane.setFont(new Font("Segoe UI", Font.BOLD, 13));

        tabbedPane.addTab("Traffic & Client Monitor", createTrafficPanel());
        tabbedPane.addTab("Worker & Replica Inspector", createInspectorPanel());
        tabbedPane.addTab("Cluster & Node Control", createClusterPanel());
        tabbedPane.addTab("Account Management", createAccountPanel());

        add(tabbedPane, BorderLayout.CENTER);

        refreshTrafficLogs();
        refreshClusterStatus();
        refreshAccountList();
    }

    private JPanel createTrafficPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        JButton refreshBtn = new JButton("Refresh Logs");
        refreshBtn.addActionListener(e -> refreshTrafficLogs());

        JCheckBox autoBox = new JCheckBox("Auto-Refresh (3s)");
        autoRefreshTimer = new Timer(3000, e -> refreshTrafficLogs());
        autoBox.addActionListener(e -> {
            if (autoBox.isSelected()) {
                autoRefreshTimer.start();
            } else {
                autoRefreshTimer.stop();
            }
        });

        trafficStatusLabel = new JLabel("Total logs loaded: 0");
        trafficStatusLabel.setFont(new Font("Segoe UI", Font.PLAIN, 12));

        topBar.add(refreshBtn);
        topBar.add(autoBox);
        topBar.add(trafficStatusLabel);

        panel.add(topBar, BorderLayout.NORTH);

        String[] headers = {"Log ID", "Client Address", "Server Node", "Command", "Routing Key", "Status", "Message", "Timestamp"};
        trafficModel = new DefaultTableModel(headers, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        trafficTable = new JTable(trafficModel);
        trafficTable.setRowHeight(24);
        trafficTable.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        trafficTable.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 12));

        panel.add(new JScrollPane(trafficTable), BorderLayout.CENTER);

        return panel;
    }

    private void refreshTrafficLogs() {
        SwingUtilities.invokeLater(() -> {
            List<Map<String, String>> logs = adminService.fetchTrafficLogs();
            trafficModel.setRowCount(0);
            for (Map<String, String> log : logs) {
                trafficModel.addRow(new Object[]{
                        log.get("log_id"),
                        log.get("client_ip"),
                        log.get("server_node"),
                        log.get("command"),
                        log.get("routing_key"),
                        log.get("status"),
                        log.get("message"),
                        log.get("created_at")
                });
            }
            trafficStatusLabel.setText("Total logs loaded: " + logs.size());
        });
    }

    private JPanel createInspectorPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel controlBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));

        controlBar.add(new JLabel("Select Node:"));
        String[] nodes = {
                "COORDINATOR (Port 5433)",
                "WORKER_1_PRIMARY (Port 5441)",
                "WORKER_1_STANDBY (Port 5442)",
                "WORKER_2_PRIMARY (Port 5451)",
                "WORKER_2_STANDBY (Port 5452)"
        };
        nodeSelector = new JComboBox<>(nodes);
        controlBar.add(nodeSelector);

        controlBar.add(new JLabel("Select Table:"));
        String[] tables = {
                "accounts",
                "transactions",
                "idempotency_keys",
                "[Custom Table]"
        };
        tableSelector = new JComboBox<>(tables);
        controlBar.add(tableSelector);

        customTableField = new JTextField(12);
        customTableField.setEnabled(false);
        controlBar.add(new JLabel("Custom:"));
        controlBar.add(customTableField);

        tableSelector.addActionListener(e -> {
            boolean isCustom = "[Custom Table]".equals(tableSelector.getSelectedItem());
            customTableField.setEnabled(isCustom);
        });

        JButton loadBtn = new JButton("Load Records");
        loadBtn.addActionListener(e -> loadInspectorData());
        controlBar.add(loadBtn);

        inspectorStatusLabel = new JLabel("Select a node and click Load Records");
        inspectorStatusLabel.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        controlBar.add(inspectorStatusLabel);

        panel.add(controlBar, BorderLayout.NORTH);

        inspectorModel = new DefaultTableModel();
        inspectorTable = new JTable(inspectorModel);
        inspectorTable.setRowHeight(24);
        inspectorTable.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        inspectorTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);

        panel.add(new JScrollPane(inspectorTable), BorderLayout.CENTER);

        return panel;
    }

    private void loadInspectorData() {
        String selectedNode = (String) nodeSelector.getSelectedItem();
        String nodeKey = "COORDINATOR";
        if (selectedNode != null) {
            if (selectedNode.startsWith("WORKER_1_PRIMARY")) nodeKey = "WORKER_1_PRIMARY";
            else if (selectedNode.startsWith("WORKER_1_STANDBY")) nodeKey = "WORKER_1_STANDBY";
            else if (selectedNode.startsWith("WORKER_2_PRIMARY")) nodeKey = "WORKER_2_PRIMARY";
            else if (selectedNode.startsWith("WORKER_2_STANDBY")) nodeKey = "WORKER_2_STANDBY";
        }

        String tableChoice = (String) tableSelector.getSelectedItem();
        String tableName = "accounts";
        if ("[Custom Table]".equals(tableChoice)) {
            tableName = customTableField.getText().trim();
        } else if (tableChoice != null) {
            tableName = tableChoice.split(" ")[0].trim();
        }

        if (tableName.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Please specify a table name", "Error", JOptionPane.ERROR_MESSAGE);
            return;
        }

        final String fNodeKey = nodeKey;
        final String fTableName = tableName;

        inspectorStatusLabel.setText("Loading from " + fNodeKey + "...");

        new Thread(() -> {
            try {
                AdminService.QueryResult result = adminService.fetchTableRecords(fNodeKey, fTableName);
                SwingUtilities.invokeLater(() -> {
                    inspectorModel.setDataVector(result.getData(), result.getColumns());
                    inspectorStatusLabel.setText("Loaded " + result.getData().size() + " records from [" + fNodeKey + "] -> " + fTableName);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    inspectorModel.setRowCount(0);
                    inspectorModel.setColumnCount(0);
                    inspectorStatusLabel.setText("Error: " + ex.getMessage());
                    JOptionPane.showMessageDialog(this, "Failed to load table: " + ex.getMessage(), "Inspection Error", JOptionPane.ERROR_MESSAGE);
                });
            }
        }).start();
    }

    private JPanel createClusterPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        JButton refreshBtn = new JButton("Check Cluster Status");
        refreshBtn.addActionListener(e -> refreshClusterStatus());

        JButton stopBtn = new JButton("Stop Selected Node");
        stopBtn.addActionListener(e -> handleContainerAction("stop"));

        JButton startBtn = new JButton("Start Selected Node");
        startBtn.addActionListener(e -> handleContainerAction("start"));

        JButton restartBtn = new JButton("Restart Selected Node");
        restartBtn.addActionListener(e -> handleContainerAction("restart"));

        topBar.add(refreshBtn);
        topBar.add(stopBtn);
        topBar.add(startBtn);
        topBar.add(restartBtn);

        panel.add(topBar, BorderLayout.NORTH);

        String[] headers = {"Node Identifier", "Role Description", "Target Container / Port", "Network Status"};
        clusterModel = new DefaultTableModel(headers, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        clusterTable = new JTable(clusterModel);
        clusterTable.setRowHeight(26);
        clusterTable.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        clusterTable.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 12));

        clusterLogArea = new JTextArea(7, 40);
        clusterLogArea.setEditable(false);
        clusterLogArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        clusterLogArea.setBackground(new Color(245, 245, 245));

        JSplitPane splitPane = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(clusterTable), new JScrollPane(clusterLogArea));
        splitPane.setResizeWeight(0.65);

        panel.add(splitPane, BorderLayout.CENTER);

        return panel;
    }

    private void refreshClusterStatus() {
        new Thread(() -> {
            String[][] nodesToCheck = {
                    {"citus_coordinator", "Citus Coordinator", "127.0.0.1", "5433"},
                    {"citus_worker_1", "Worker 1 Primary", "127.0.0.1", "5441"},
                    {"citus_worker_1_standby", "Worker 1 Standby Replica", "127.0.0.1", "5442"},
                    {"citus_worker_2", "Worker 2 Primary", "127.0.0.1", "5451"},
                    {"citus_worker_2_standby", "Worker 2 Standby Replica", "127.0.0.1", "5452"},
                    {"bank_server_1", "Bank Server Node 1", "127.0.0.1", "8080"},
                    {"bank_server_2", "Bank Server Node 2", "127.0.0.1", "8081"},
                    {"load_balancer", "Consistent Hash Load Balancer", "127.0.0.1", "9000"}
            };

            Vector<Vector<Object>> rows = new Vector<>();
            for (String[] n : nodesToCheck) {
                Vector<Object> r = new Vector<>();
                r.add(n[0]);
                r.add(n[1]);
                r.add(n[2] + ":" + n[3]);

                boolean open = adminService.isTcpPortOpen(n[2], Integer.parseInt(n[3]), 800);
                r.add(open ? "ONLINE" : "OFFLINE");
                rows.add(r);
            }

            SwingUtilities.invokeLater(() -> {
                clusterModel.setRowCount(0);
                for (Vector<Object> r : rows) {
                    clusterModel.addRow(r);
                }
            });
        }).start();
    }

    private void handleContainerAction(String action) {
        int selected = clusterTable.getSelectedRow();
        if (selected < 0) {
            JOptionPane.showMessageDialog(this, "Please select a node row in table", "Warning", JOptionPane.WARNING_MESSAGE);
            return;
        }

        String containerId = (String) clusterModel.getValueAt(selected, 0);
        if (containerId.startsWith("bank_server") || containerId.startsWith("load_balancer")) {
            JOptionPane.showMessageDialog(this, "Application servers are managed via process launcher", "Info", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        clusterLogArea.append("Executing " + action.toUpperCase() + " on " + containerId + "...\n");

        new Thread(() -> {
            String res = adminService.controlContainer(containerId, action);
            SwingUtilities.invokeLater(() -> {
                clusterLogArea.append(res + "\n");
                refreshClusterStatus();
            });
        }).start();
    }

    private JPanel createAccountPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        JButton refreshBtn = new JButton("Refresh Accounts");
        refreshBtn.addActionListener(e -> refreshAccountList());

        JButton lockBtn = new JButton("Lock Account (LOCKED)");
        lockBtn.addActionListener(e -> setAccountStatus("LOCKED"));

        JButton unlockBtn = new JButton("Unlock Account (ACTIVE)");
        unlockBtn.addActionListener(e -> setAccountStatus("ACTIVE"));

        accountStatusLabel = new JLabel("Accounts loaded: 0");

        topBar.add(refreshBtn);
        topBar.add(lockBtn);
        topBar.add(unlockBtn);
        topBar.add(accountStatusLabel);

        panel.add(topBar, BorderLayout.NORTH);

        String[] headers = {"Account ID", "Full Name", "CCCD", "Phone", "Balance (VNĐ)", "Status", "Created At", "Failed PIN", "Locked Until"};
        accountModel = new DefaultTableModel(headers, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        accountTable = new JTable(accountModel);
        accountTable.setRowHeight(24);
        accountTable.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        accountTable.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 12));

        JPanel formPanel = new JPanel(new GridLayout(4, 4, 8, 8));
        formPanel.setBorder(BorderFactory.createTitledBorder("Create New User Account"));

        newAccIdField = new JTextField();
        newAccNameField = new JTextField();
        newAccCccdField = new JTextField();
        newAccPhoneField = new JTextField();
        newAccPassField = new JPasswordField();
        newAccPinField = new JTextField();
        newAccBalanceField = new JTextField("0.00");

        formPanel.add(new JLabel("Account ID (6-20 digits):"));
        formPanel.add(newAccIdField);
        formPanel.add(new JLabel("Full Name:"));
        formPanel.add(newAccNameField);

        formPanel.add(new JLabel("CCCD (9-12 digits):"));
        formPanel.add(newAccCccdField);
        formPanel.add(new JLabel("Phone (10-11 digits):"));
        formPanel.add(newAccPhoneField);

        formPanel.add(new JLabel("Password (min 6 chars):"));
        formPanel.add(newAccPassField);
        formPanel.add(new JLabel("PIN (6 digits):"));
        formPanel.add(newAccPinField);

        formPanel.add(new JLabel("Initial Balance:"));
        formPanel.add(newAccBalanceField);

        JButton createBtn = new JButton("Submit Create Account");
        createBtn.addActionListener(e -> handleCreateAccount());
        formPanel.add(createBtn);

        JSplitPane splitPane = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(accountTable), formPanel);
        splitPane.setResizeWeight(0.65);

        panel.add(splitPane, BorderLayout.CENTER);

        return panel;
    }

    private void refreshAccountList() {
        new Thread(() -> {
            try {
                List<Map<String, String>> accounts = adminService.fetchAccountsList();
                SwingUtilities.invokeLater(() -> {
                    accountModel.setRowCount(0);
                    for (Map<String, String> acc : accounts) {
                        accountModel.addRow(new Object[]{
                                acc.get("account_id"),
                                acc.get("full_name"),
                                acc.get("cccd"),
                                acc.get("phone"),
                                acc.get("balance"),
                                acc.get("status"),
                                acc.get("created_at"),
                                acc.get("failed_pin_attempts"),
                                acc.get("pin_locked_until")
                        });
                    }
                    accountStatusLabel.setText("Accounts loaded: " + accounts.size());
                });
            } catch (SQLException e) {
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, "Failed to load accounts: " + e.getMessage(), "Error", JOptionPane.ERROR_MESSAGE));
            }
        }).start();
    }

    private void setAccountStatus(String newStatus) {
        int selected = accountTable.getSelectedRow();
        if (selected < 0) {
            JOptionPane.showMessageDialog(this, "Please select an account row first", "Warning", JOptionPane.WARNING_MESSAGE);
            return;
        }

        String accId = (String) accountModel.getValueAt(selected, 0);
        int confirm = JOptionPane.showConfirmDialog(this, "Set status of " + accId + " to " + newStatus + "?", "Confirm Action", JOptionPane.YES_NO_OPTION);
        if (confirm != JOptionPane.YES_OPTION) return;

        new Thread(() -> {
            try {
                boolean ok = adminService.updateAccountStatus(accId, newStatus);
                SwingUtilities.invokeLater(() -> {
                    if (ok) {
                        JOptionPane.showMessageDialog(this, "Account " + accId + " status updated to " + newStatus, "Success", JOptionPane.INFORMATION_MESSAGE);
                        refreshAccountList();
                    } else {
                        JOptionPane.showMessageDialog(this, "Failed to update status", "Error", JOptionPane.ERROR_MESSAGE);
                    }
                });
            } catch (SQLException e) {
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, "Database error: " + e.getMessage(), "Error", JOptionPane.ERROR_MESSAGE));
            }
        }).start();
    }

    private void handleCreateAccount() {
        String id = newAccIdField.getText().trim();
        String name = newAccNameField.getText().trim();
        String cccd = newAccCccdField.getText().trim();
        String phone = newAccPhoneField.getText().trim();
        String pass = new String(newAccPassField.getPassword());
        String pin = newAccPinField.getText().trim();
        String balStr = newAccBalanceField.getText().trim();

        BigDecimal balance;
        try {
            balance = new BigDecimal(balStr);
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this, "Invalid initial balance format", "Error", JOptionPane.ERROR_MESSAGE);
            return;
        }

        new Thread(() -> {
            try {
                boolean ok = adminService.createAccount(id, name, cccd, phone, pass, pin, balance);
                SwingUtilities.invokeLater(() -> {
                    if (ok) {
                        JOptionPane.showMessageDialog(this, "Account " + id + " created and synchronized successfully!", "Success", JOptionPane.INFORMATION_MESSAGE);
                        newAccIdField.setText("");
                        newAccNameField.setText("");
                        newAccCccdField.setText("");
                        newAccPhoneField.setText("");
                        newAccPassField.setText("");
                        newAccPinField.setText("");
                        newAccBalanceField.setText("0.00");
                        refreshAccountList();
                    } else {
                        JOptionPane.showMessageDialog(this, "Could not create account", "Error", JOptionPane.ERROR_MESSAGE);
                    }
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, "Error: " + ex.getMessage(), "Input / Database Error", JOptionPane.ERROR_MESSAGE));
            }
        }).start();
    }
}

