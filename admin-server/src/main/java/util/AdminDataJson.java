package util;

import java.util.ArrayList;
import java.util.List;
import java.util.Vector;

/**
 * Tiện ích JSON cho bảng động của tab "Data Inspector" trên admin console.
 *
 * <p>Response của lệnh {@code ADMIN_TABLE_RECORDS} có dạng:
 * <pre>{"columns":["c1","c2"],"rows":[["v1","v2"],["v3",null]]}</pre>
 *
 * <p>Class này được cả tầng backend (service AdminClusterService) và tầng UI dùng chung.
 */
public final class AdminDataJson {

    private AdminDataJson() {
    }

    /**
     * Chuyển kết quả đọc bảng (giống QueryResult cũ) sang JSON để đưa vào {@code Response.data}.
     *
     * @param columns danh sách tên cột
     * @param rows    dữ liệu từng dòng (giá trị có thể null)
     * @return JSON dạng {@code {"columns":[...],"rows":[[...]]}}
     */
    public static String toTableJson(Vector<String> columns, Vector<Vector<Object>> rows) {
        StringBuilder sb = new StringBuilder("{\"columns\":[");
        if (columns != null) {
            for (int i = 0; i < columns.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                appendString(sb, columns.get(i));
            }
        }
        sb.append("],\"rows\":[");
        if (rows != null) {
            for (int i = 0; i < rows.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append('[');
                Vector<Object> row = rows.get(i);
                if (row != null) {
                    for (int j = 0; j < row.size(); j++) {
                        if (j > 0) {
                            sb.append(',');
                        }
                        appendValue(sb, row.get(j));
                    }
                }
                sb.append(']');
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    /**
     * Parse JSON bảng động do {@link #toTableJson(Vector, Vector)} sinh ra.
     * Chuỗi rỗng / null / JSON hỏng đều trả về {@link TableData} rỗng (không ném exception).
     *
     * @param json JSON dạng object có 2 khóa {@code columns} và {@code rows}
     * @return dữ liệu bảng (columns + rows) dạng chuỗi
     */
    public static TableData parseTableJson(String json) {
        List<String> columns = new ArrayList<>();
        List<List<String>> rows = new ArrayList<>();

        if (json == null || json.trim().isEmpty()) {
            return new TableData(columns, rows);
        }
        String s = json.trim();

        // ---- columns ----
        int columnsKey = s.indexOf("\"columns\"");
        if (columnsKey >= 0) {
            int open = s.indexOf('[', columnsKey);
            if (open >= 0) {
                int close = findMatching(s, open);
                if (close > open) {
                    String body = s.substring(open + 1, close);
                    for (String item : splitTopLevel(body, ',')) {
                        columns.add(stripQuotes(item));
                    }
                }
            }
        }

        // ---- rows ----
        int rowsKey = s.indexOf("\"rows\"");
        if (rowsKey >= 0) {
            int open = s.indexOf('[', rowsKey);
            if (open >= 0) {
                int close = findMatching(s, open);
                if (close > open) {
                    String body = s.substring(open + 1, close);
                    for (String rowItem : splitTopLevel(body, ',')) {
                        String trimmed = rowItem.trim();
                        if (!trimmed.startsWith("[")) {
                            continue;
                        }
                        int rowClose = findMatching(trimmed, 0);
                        String rowBody = rowClose > 0 ? trimmed.substring(1, rowClose) : "";
                        List<String> cells = new ArrayList<>();
                        for (String cell : splitTopLevel(rowBody, ',')) {
                            cells.add(stripQuotes(cell));
                        }
                        rows.add(cells);
                    }
                }
            }
        }

        return new TableData(columns, rows);
    }

    // ==================== JSON helpers ====================

    private static void appendValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
            return;
        }
        if (value instanceof Number || value instanceof Boolean) {
            sb.append(value);
            return;
        }
        appendString(sb, String.valueOf(value));
    }

    private static void appendString(StringBuilder sb, String value) {
        if (value == null) {
            sb.append("null");
            return;
        }
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    /**
     * Tìm vị trí đóng (']' hoặc '}') tương ứng với ký tự mở tại {@code openIndex}.
     */
    private static int findMatching(String s, int openIndex) {
        if (openIndex < 0 || openIndex >= s.length()) {
            return -1;
        }
        char openChar = s.charAt(openIndex);
        char closeChar = openChar == '[' ? ']' : '}';
        int depth = 0;
        boolean inQuotes = false;
        boolean escape = false;
        for (int i = openIndex; i < s.length(); i++) {
            char c = s.charAt(i);
            if (escape) {
                escape = false;
                continue;
            }
            if (c == '\\') {
                escape = true;
                continue;
            }
            if (c == '"') {
                inQuotes = !inQuotes;
                continue;
            }
            if (inQuotes) {
                continue;
            }
            if (c == openChar) {
                depth++;
            } else if (c == closeChar) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * Tách nội dung mảng/object thành từng phần tử ở mức ngoài cùng theo dấu {@code sep}.
     */
    private static List<String> splitTopLevel(String body, char sep) {
        List<String> items = new ArrayList<>();
        if (body == null || body.isEmpty()) {
            return items;
        }
        int depth = 0;
        boolean inQuotes = false;
        boolean escape = false;
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (escape) {
                current.append(c);
                escape = false;
                continue;
            }
            if (c == '\\') {
                current.append(c);
                escape = true;
                continue;
            }
            if (c == '"') {
                inQuotes = !inQuotes;
                current.append(c);
                continue;
            }
            if (!inQuotes) {
                if (c == '[' || c == '{') {
                    depth++;
                    current.append(c);
                    continue;
                }
                if (c == ']' || c == '}') {
                    depth--;
                    current.append(c);
                    continue;
                }
                if (c == sep && depth == 0) {
                    String item = current.toString().trim();
                    if (!item.isEmpty()) {
                        items.add(item);
                    }
                    current.setLength(0);
                    continue;
                }
            }
            current.append(c);
        }
        String last = current.toString().trim();
        if (!last.isEmpty()) {
            items.add(last);
        }
        return items;
    }

    /**
     * Bỏ dấu nháy bao ngoài + giải escape; {@code null} literal trả về chuỗi rỗng để dễ hiển thị.
     */
    private static String stripQuotes(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if ("null".equalsIgnoreCase(s)) {
            return "";
        }
        if (s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"') {
            return unescape(s.substring(1, s.length() - 1));
        }
        return s;
    }

    private static String unescape(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) {
                sb.append(c);
                continue;
            }
            char next = s.charAt(++i);
            switch (next) {
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case '"' -> sb.append('"');
                case '\\' -> sb.append('\\');
                case '/' -> sb.append('/');
                case 'u' -> {
                    if (i + 4 < s.length()) {
                        String hex = s.substring(i + 1, i + 5);
                        try {
                            sb.append((char) Integer.parseInt(hex, 16));
                            i += 4;
                        } catch (NumberFormatException ignored) {
                            sb.append("\\u");
                        }
                    } else {
                        sb.append("\\u");
                    }
                }
                default -> sb.append(next);
            }
        }
        return sb.toString();
    }

    /**
     * Dữ liệu bảng động đã parse: danh sách cột + dữ liệu từng dòng dạng chuỗi.
     */
    public static final class TableData {
        private final List<String> columns;
        private final List<List<String>> rows;

        public TableData() {
            this.columns = new ArrayList<>();
            this.rows = new ArrayList<>();
        }

        public TableData(List<String> columns, List<List<String>> rows) {
            this.columns = columns != null ? columns : new ArrayList<>();
            this.rows = rows != null ? rows : new ArrayList<>();
        }

        public List<String> getColumns() {
            return columns;
        }

        public List<List<String>> getRows() {
            return rows;
        }

        public boolean isEmpty() {
            return rows.isEmpty();
        }

        public int getRowCount() {
            return rows.size();
        }

        public int getColumnCount() {
            return columns.size();
        }

        @Override
        public String toString() {
            return "TableData{columns=" + columns + ", rows=" + rows.size() + "}";
        }
    }
}
