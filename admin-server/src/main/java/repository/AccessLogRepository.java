package repository;

import dto.admin.AdminAccessLogQueryDTO;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Đọc bảng {@code system_access_logs} (log truy cập hệ thống do bank server ghi).
 *
 * <p>Bảng là "optional": nếu chưa tồn tại hoặc DB lỗi → trả danh sách rỗng, không ném exception.</p>
 */
public class AccessLogRepository {

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 1000;

    public List<Map<String, String>> search(AdminAccessLogQueryDTO query) {
        List<Map<String, String>> rows = new ArrayList<>();
        AdminAccessLogQueryDTO q = query != null ? query : new AdminAccessLogQueryDTO();

        List<Object> params = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");

        String command = trimToNull(q.getCommand());
        if (command != null) {
            where.append(" AND command = ?");
            params.add(command.toUpperCase(Locale.ROOT));
        }

        String status = trimToNull(q.getStatus());
        if (status != null) {
            where.append(" AND status = ?");
            params.add(status.toUpperCase(Locale.ROOT));
        }

        String keyword = trimToNull(q.getKeyword());
        if (keyword != null) {
            where.append(" AND (client_ip ILIKE ? OR server_node ILIKE ? OR command ILIKE ? OR message ILIKE ?)");
            String like = "%" + keyword + "%";
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }

        int limit = q.getLimit() <= 0 ? DEFAULT_LIMIT : Math.min(q.getLimit(), MAX_LIMIT);

        String sql = "SELECT log_id, client_ip, server_node, command, routing_key, status, message, created_at "
                + "FROM system_access_logs" + where + " ORDER BY created_at DESC LIMIT ?";

        try (Connection conn = AdminDB.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            int index = 1;
            for (Object param : params) {
                ps.setString(index++, String.valueOf(param));
            }
            ps.setInt(index, limit);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    row.put("log_id", rs.getString("log_id"));
                    row.put("client_ip", rs.getString("client_ip"));
                    row.put("server_node", rs.getString("server_node"));
                    row.put("command", rs.getString("command"));
                    row.put("routing_key", rs.getString("routing_key"));
                    row.put("status", rs.getString("status"));
                    row.put("message", rs.getString("message"));
                    Timestamp createdAt = rs.getTimestamp("created_at");
                    row.put("created_at", createdAt != null ? createdAt.toString() : "");
                    rows.add(row);
                }
            }
        } catch (SQLException e) {
            System.err.println("[AccessLogRepository] (Không đọc được system_access_logs: " + e.getMessage() + ")");
        }
        return rows;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
