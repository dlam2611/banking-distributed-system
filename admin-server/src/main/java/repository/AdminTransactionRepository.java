package repository;

import dto.admin.AdminTransactionQueryDTO;
import model.Transaction;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Truy cập bảng {@code transactions} trên coordinator (đọc + ghi trong transaction của service).
 *
 * <p>Hỗ trợ lọc/phân trang, tổng hợp số liệu và đọc chi tiết 1 giao dịch.</p>
 */
public class AdminTransactionRepository {

    /** Định tuyến coordinator/standby theo cụm của tài khoản. */
    private static final AdminConnectionRouter ROUTER = new AdminConnectionRouter();

    private static final String SELECT_COLUMNS =
            "transaction_id, from_account, to_account, amount, transaction_type, status, description, created_at";

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 500;

    // ============================ đọc dữ liệu ============================

    public TransactionPage search(AdminTransactionQueryDTO query) throws SQLException {
        AdminTransactionQueryDTO q = query != null ? query : new AdminTransactionQueryDTO();
        List<Object> params = new ArrayList<>();
        String where = buildWhere(q, params);

        int page = Math.max(q.getPage(), 1);
        int pageSize = normalizePageSize(q.getPageSize());

        String sql = "SELECT " + SELECT_COLUMNS + " FROM transactions" + where
                + " ORDER BY created_at DESC LIMIT ? OFFSET ?";
        String countSql = "SELECT COUNT(*) AS total, COALESCE(SUM(amount), 0) AS total_amount "
                + "FROM transactions" + where;

        List<Transaction> rows = new ArrayList<>();
        int total = 0;
        BigDecimal totalAmount = BigDecimal.ZERO;

        boolean scopedToAccount = q.getAccountId() != null && !q.getAccountId().trim().isEmpty();
        try (Connection conn = scopedToAccount ? ROUTER.forAccount(q.getAccountId().trim()) : AdminDB.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                int index = bindAll(ps, params, 1);
                ps.setInt(index++, pageSize);
                ps.setInt(index, (page - 1) * pageSize);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        rows.add(mapRow(rs));
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(countSql)) {
                bindAll(ps, params, 1);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        total = rs.getInt("total");
                        BigDecimal sum = rs.getBigDecimal("total_amount");
                        totalAmount = sum != null ? sum : BigDecimal.ZERO;
                    }
                }
            }
        }

        return new TransactionPage(rows, total, totalAmount);
    }

    public Transaction findById(String transactionId, String fromAccount) throws SQLException {
        if (transactionId == null || transactionId.trim().isEmpty()) {
            return null;
        }
        String account = fromAccount != null ? fromAccount.trim() : "";
        boolean hasFromAccount = !account.isEmpty();

        String sql = "SELECT " + SELECT_COLUMNS + " FROM transactions WHERE transaction_id = ?"
                + (hasFromAccount ? " AND from_account = ?" : "")
                + " ORDER BY created_at DESC LIMIT 1";

        try (Connection conn = hasFromAccount ? ROUTER.forAccount(account) : AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, transactionId.trim());
            if (hasFromAccount) {
                ps.setString(2, account);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapRow(rs);
                }
            }
        }
        return null;
    }

    /**
     * Tổng hợp số liệu giao dịch theo tài khoản + khoảng thời gian.
     *
     * <p>Quy ước phân loại vào/ra:</p>
     * <ul>
     *     <li>Có {@code accountId}: giao dịch có {@code to_account = accountId} là TIỀN VÀO,
     *         {@code from_account = accountId} là TIỀN RA (trừ loại ADMIN_CREDIT/ADMIN_DEBIT
     *         được phân loại theo chính tên loại để tránh đếm trùng).</li>
     *     <li>Không có {@code accountId}: phân loại theo tên loại (chứa CREDIT/DEPOSIT là vào,
     *         DEBIT/WITHDRAW là ra).</li>
     * </ul>
     *
     * @return map key: {@code totalTransactions, creditCount, debitCount, totalCreditAmount,
     * totalDebitAmount, totalAmount, fromDate, toDate, accountId}.
     */
    public Map<String, String> summary(String accountId, LocalDateTime fromDate, LocalDateTime toDate)
            throws SQLException {
        String account = trimToNull(accountId);
        List<Object> baseParams = new ArrayList<>();
        String baseWhere = buildSummaryWhere(account, fromDate, toDate, baseParams);

        Aggregate totals;
        Aggregate credits;
        Aggregate debits;

        try (Connection conn = (account != null && !account.trim().isEmpty())
                ? ROUTER.forAccount(account.trim()) : AdminDB.getConnection()) {
            totals = aggregate(conn, baseWhere, baseParams);

            List<Object> creditParams = new ArrayList<>(baseParams);
            String creditWhere = baseWhere + creditCondition(account, creditParams);
            credits = aggregate(conn, creditWhere, creditParams);

            List<Object> debitParams = new ArrayList<>(baseParams);
            String debitWhere = baseWhere + debitCondition(account, debitParams);
            debits = aggregate(conn, debitWhere, debitParams);
        }

        Map<String, String> result = new LinkedHashMap<>();
        result.put("totalTransactions", String.valueOf(totals.count()));
        result.put("creditCount", String.valueOf(credits.count()));
        result.put("debitCount", String.valueOf(debits.count()));
        result.put("totalCreditAmount", credits.amount().toPlainString());
        result.put("totalDebitAmount", debits.amount().toPlainString());
        result.put("totalAmount", totals.amount().toPlainString());
        result.put("fromDate", fromDate != null ? fromDate.toString() : "");
        result.put("toDate", toDate != null ? toDate.toString() : "");
        result.put("accountId", account != null ? account : "");
        return result;
    }

    // ============================ ghi dữ liệu ============================

    public boolean insert(Connection conn, Transaction tx) throws SQLException {
        String sql = "INSERT INTO transactions (transaction_id, from_account, to_account, amount, "
                + "transaction_type, status, description, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (transaction_id, from_account) DO NOTHING";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            String transactionId = tx.getTransactionId();
            if (transactionId == null || transactionId.trim().isEmpty()) {
                transactionId = UUID.randomUUID().toString();
                tx.setTransactionId(transactionId);
            }
            LocalDateTime createdAt = tx.getCreatedAt() != null ? tx.getCreatedAt() : LocalDateTime.now();
            tx.setCreatedAt(createdAt);

            ps.setString(1, transactionId);
            ps.setString(2, tx.getFromAccount());
            ps.setString(3, tx.getToAccount());
            ps.setBigDecimal(4, tx.getAmount());
            ps.setString(5, tx.getTransactionType() != null ? tx.getTransactionType() : "TRANSFER");
            ps.setString(6, tx.getStatus() != null ? tx.getStatus() : "SUCCESS");
            ps.setString(7, tx.getDescription());
            ps.setTimestamp(8, Timestamp.valueOf(createdAt));
            return ps.executeUpdate() > 0;
        }
    }

    // ============================ đếm (không ném exception) ============================

    public int countAll() {
        return countWhere("SELECT COUNT(*) FROM transactions");
    }

    public int countToday() {
        return countWhere("SELECT COUNT(*) FROM transactions WHERE created_at >= CURRENT_DATE");
    }

    // ============================ helpers ============================

    private int countWhere(String sql) {
        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            System.err.println("[AdminTransactionRepository] (Lỗi đếm giao dịch: " + e.getMessage() + ")");
        }
        return 0;
    }

    private String buildWhere(AdminTransactionQueryDTO q, List<Object> params) {
        StringBuilder sb = new StringBuilder(" WHERE 1=1");

        String accountId = trimToNull(q.getAccountId());
        if (accountId != null) {
            sb.append(" AND (from_account = ? OR to_account = ?)");
            params.add(accountId);
            params.add(accountId);
        }

        String type = trimToNull(q.getTransactionType());
        if (type != null) {
            sb.append(" AND transaction_type = ?");
            params.add(type.toUpperCase(Locale.ROOT));
        }

        String status = trimToNull(q.getStatus());
        if (status != null) {
            sb.append(" AND status = ?");
            params.add(status.toUpperCase(Locale.ROOT));
        }

        String keyword = trimToNull(q.getKeyword());
        if (keyword != null) {
            sb.append(" AND (transaction_id ILIKE ? OR description ILIKE ?)");
            String like = "%" + keyword + "%";
            params.add(like);
            params.add(like);
        }

        if (q.getFromDate() != null) {
            sb.append(" AND created_at >= ?");
            params.add(Timestamp.valueOf(q.getFromDate()));
        }
        if (q.getToDate() != null) {
            sb.append(" AND created_at <= ?");
            params.add(Timestamp.valueOf(q.getToDate()));
        }
        if (q.getMinAmount() != null) {
            sb.append(" AND amount >= ?");
            params.add(q.getMinAmount());
        }
        if (q.getMaxAmount() != null) {
            sb.append(" AND amount <= ?");
            params.add(q.getMaxAmount());
        }

        return sb.toString();
    }

    private String buildSummaryWhere(String accountId, LocalDateTime fromDate, LocalDateTime toDate,
                                     List<Object> params) {
        StringBuilder sb = new StringBuilder(" WHERE 1=1");
        if (accountId != null) {
            sb.append(" AND (from_account = ? OR to_account = ?)");
            params.add(accountId);
            params.add(accountId);
        }
        if (fromDate != null) {
            sb.append(" AND created_at >= ?");
            params.add(Timestamp.valueOf(fromDate));
        }
        if (toDate != null) {
            sb.append(" AND created_at <= ?");
            params.add(Timestamp.valueOf(toDate));
        }
        return sb.toString();
    }

    /**
     * Điều kiện các giao dịch TIỀN VÀO. Với {@code account}: cộng thêm trường hợp nhận tiền
     * ({@code to_account = account}) trừ các loại đã được phân loại là tiền ra.
     */
    private String creditCondition(String account, List<Object> params) {
        if (account == null) {
            return " AND (transaction_type ILIKE '%CREDIT%' OR transaction_type ILIKE '%DEPOSIT%')";
        }
        params.add(account);
        return " AND (transaction_type ILIKE '%CREDIT%' OR transaction_type ILIKE '%DEPOSIT%'"
                + " OR (to_account = ? AND transaction_type NOT ILIKE '%DEBIT%'"
                + " AND transaction_type NOT ILIKE '%WITHDRAW%'))";
    }

    /**
     * Điều kiện các giao dịch TIỀN RA. Với {@code account}: cộng thêm trường hợp chuyển tiền
     * ({@code from_account = account}) trừ các loại đã được phân loại là tiền vào.
     */
    private String debitCondition(String account, List<Object> params) {
        if (account == null) {
            return " AND (transaction_type ILIKE '%DEBIT%' OR transaction_type ILIKE '%WITHDRAW%')";
        }
        params.add(account);
        return " AND (transaction_type ILIKE '%DEBIT%' OR transaction_type ILIKE '%WITHDRAW%'"
                + " OR (from_account = ? AND transaction_type NOT ILIKE '%CREDIT%'"
                + " AND transaction_type NOT ILIKE '%DEPOSIT%'))";
    }

    private Aggregate aggregate(Connection conn, String where, List<Object> params) throws SQLException {
        String sql = "SELECT COUNT(*) AS cnt, COALESCE(SUM(amount), 0) AS amount FROM transactions" + where;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindAll(ps, params, 1);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    BigDecimal amount = rs.getBigDecimal("amount");
                    return new Aggregate(rs.getInt("cnt"), amount != null ? amount : BigDecimal.ZERO);
                }
            }
        }
        return new Aggregate(0, BigDecimal.ZERO);
    }

    private int bindAll(PreparedStatement ps, List<Object> params, int startIndex) throws SQLException {
        int index = startIndex;
        for (Object param : params) {
            if (param == null) {
                ps.setObject(index++, null);
            } else if (param instanceof BigDecimal value) {
                ps.setBigDecimal(index++, value);
            } else if (param instanceof Timestamp value) {
                ps.setTimestamp(index++, value);
            } else if (param instanceof Integer value) {
                ps.setInt(index++, value);
            } else {
                ps.setString(index++, String.valueOf(param));
            }
        }
        return index;
    }

    private int normalizePageSize(int pageSize) {
        if (pageSize <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(pageSize, MAX_PAGE_SIZE);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Đọc giao dịch của một tập tài khoản (dùng cho đối soát coordinator ↔ standby).
     * Chia batch để tránh quá nhiều tham số SQL.
     */
    public List<Transaction> findByAccounts(java.util.Collection<String> accountIds) throws SQLException {
        List<Transaction> result = new ArrayList<>();
        if (accountIds == null || accountIds.isEmpty()) {
            return result;
        }
        List<String> ids = new ArrayList<>(accountIds);
        final int batchSize = 500;

        for (int start = 0; start < ids.size(); start += batchSize) {
            List<String> batch = ids.subList(start, Math.min(ids.size(), start + batchSize));
            StringBuilder sql = new StringBuilder(
                    "SELECT transaction_id, from_account, to_account, amount, transaction_type, status, description, created_at " +
                    "FROM transactions WHERE from_account IN (");
            for (int i = 0; i < batch.size(); i++) {
                if (i > 0) sql.append(',');
                sql.append('?');
            }
            sql.append(") OR to_account IN (");
            for (int i = 0; i < batch.size(); i++) {
                if (i > 0) sql.append(',');
                sql.append('?');
            }
            sql.append(')');

            try (Connection conn = AdminDB.getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                int index = 1;
                for (String id : batch) {
                    ps.setString(index++, id);
                }
                for (String id : batch) {
                    ps.setString(index++, id);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        result.add(mapRow(rs));
                    }
                }
            }
        }
        return result;
    }

    private Transaction mapRow(ResultSet rs) throws SQLException {
        Transaction tx = new Transaction();
        tx.setTransactionId(rs.getString("transaction_id"));
        tx.setFromAccount(rs.getString("from_account"));
        tx.setToAccount(rs.getString("to_account"));
        tx.setAmount(rs.getBigDecimal("amount"));
        tx.setTransactionType(rs.getString("transaction_type"));
        tx.setStatus(rs.getString("status"));
        tx.setDescription(rs.getString("description"));

        Timestamp ts = rs.getTimestamp("created_at");
        tx.setCreatedAt(ts != null ? ts.toLocalDateTime() : LocalDateTime.now());
        return tx;
    }

    /** Kết quả 1 phép đếm/tổng hợp. */
    private record Aggregate(int count, BigDecimal amount) {
    }
}
