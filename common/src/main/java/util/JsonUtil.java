package util;

import dto.CashDTO;
import dto.LoginDTO;
import dto.RegisterDTO;
import dto.TransferDTO;
import dto.admin.AdminAccessLogQueryDTO;
import dto.admin.AdminAccountQueryDTO;
import dto.admin.AdminAccountStatusDTO;
import dto.admin.AdminAdjustBalanceDTO;
import dto.admin.AdminChangePasswordDTO;
import dto.admin.AdminContainerActionDTO;
import dto.admin.AdminCreateAccountDTO;
import dto.admin.AdminCreateUserDTO;
import dto.admin.AdminLoginDTO;
import dto.admin.AdminResetPinDTO;
import dto.admin.AdminTableQueryDTO;
import dto.admin.AdminTransactionKeyDTO;
import dto.admin.AdminTransactionQueryDTO;
import dto.admin.AdminUpdateAccountDTO;
import dto.admin.AdminUserStatusDTO;
import model.Account;
import model.AdminUser;
import model.Request;
import model.Response;
import model.Transaction;
import protocol.Command;
import protocol.MessageType;
import protocol.Status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class JsonUtil {

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private JsonUtil() {}

    /** Lấy giá trị chuỗi của một field trong JSON phẳng (dùng cho payload đơn giản). */
    public static String getStringField(String json, String field) {
        if (json == null || field == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"" + java.util.regex.Pattern.quote(field) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
                .matcher(json);
        return m.find() ? m.group(1) : null;
    }

    /** Lấy giá trị số nguyên của một field trong JSON phẳng. */
    public static Integer getIntField(String json, String field) {
        if (json == null || field == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"" + java.util.regex.Pattern.quote(field) + "\"\\s*:\\s*(\\d+)")
                .matcher(json);
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    public static String toJson(Object obj) {
        if (obj == null) return "null";

        if (obj instanceof Request) {
            Request r = (Request) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "requestId", r.getRequestId(), true);
            appendField(sb, "messageType", r.getMessageType() != null ? r.getMessageType().name() : null, false);
            appendField(sb, "command", r.getCommand() != null ? r.getCommand().name() : null, false);
            appendField(sb, "accountId", r.getAccountId(), false);
            appendField(sb, "token", r.getToken(), false);
            appendField(sb, "payload", r.getPayload(), false);
            sb.append(",\"timestamp\":").append(r.getTimestamp());
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof Response) {
            Response r = (Response) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "requestId", r.getRequestId(), true);
            appendField(sb, "messageType", r.getMessageType() != null ? r.getMessageType().name() : null, false);
            appendField(sb, "status", r.getStatus() != null ? r.getStatus().name() : null, false);
            appendField(sb, "message", r.getMessage(), false);
            appendField(sb, "data", r.getData(), false);
            appendField(sb, "token", r.getToken(), false);
            appendField(sb, "serverNodeId", r.getServerNodeId(), false);
            sb.append(",\"timestamp\":").append(r.getTimestamp());
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof Account) {
            Account a = (Account) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "accountId", a.getAccountId(), true);
            appendField(sb, "fullName", a.getFullName(), false);
            appendField(sb, "cccd", a.getCccd(), false);
            appendField(sb, "phone", a.getPhone(), false);
            appendField(sb, "password", a.getPassword(), false);
            appendField(sb, "pin", a.getPin(), false);
            appendField(sb, "balance", a.getBalance() != null ? a.getBalance().toPlainString() : "0", false);
            appendField(sb, "status", a.getStatus(), false);
            appendField(sb, "createdAt", a.getCreatedAt() != null ? a.getCreatedAt().format(DATE_TIME_FORMATTER) : null, false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof Transaction) {
            Transaction t = (Transaction) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "transactionId", t.getTransactionId(), true);
            appendField(sb, "fromAccount", t.getFromAccount(), false);
            appendField(sb, "toAccount", t.getToAccount(), false);
            appendField(sb, "amount", t.getAmount() != null ? t.getAmount().toPlainString() : "0", false);
            appendField(sb, "transactionType", t.getTransactionType(), false);
            appendField(sb, "status", t.getStatus(), false);
            appendField(sb, "description", t.getDescription(), false);
            appendField(sb, "counterpartyName", t.getCounterpartyName(), false);
            appendField(sb, "createdAt", t.getCreatedAt() != null ? t.getCreatedAt().format(DATE_TIME_FORMATTER) : null, false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof LoginDTO) {
            LoginDTO d = (LoginDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "cccd", d.getCccd(), true);
            appendField(sb, "password", d.getPassword(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof RegisterDTO) {
            RegisterDTO d = (RegisterDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "accountId", d.getAccountId(), true);
            appendField(sb, "fullName", d.getFullName(), false);
            appendField(sb, "cccd", d.getCccd(), false);
            appendField(sb, "phone", d.getPhone(), false);
            appendField(sb, "password", d.getPassword(), false);
            appendField(sb, "pin", d.getPin(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof TransferDTO) {
            TransferDTO d = (TransferDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "toAccount", d.getToAccount(), true);
            appendField(sb, "amount", d.getAmount() != null ? d.getAmount().toPlainString() : "0", false);
            appendField(sb, "pin", d.getPin(), false);
            appendField(sb, "description", d.getDescription(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof CashDTO) {
            CashDTO d = (CashDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "amount", d.getAmount() != null ? d.getAmount().toPlainString() : "0", true);
            appendField(sb, "pin", d.getPin(), false);
            appendField(sb, "description", d.getDescription(), false);
            sb.append("}");
            return sb.toString();
        }

        // ===== DTO quản trị (admin-server) =====
        if (obj instanceof AdminUser) {
            return toAdminUserJson((AdminUser) obj);
        }

        if (obj instanceof AdminLoginDTO) {
            AdminLoginDTO d = (AdminLoginDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "username", d.getUsername(), true);
            appendField(sb, "password", d.getPassword(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminCreateAccountDTO) {
            AdminCreateAccountDTO d = (AdminCreateAccountDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "accountId", d.getAccountId(), true);
            appendField(sb, "fullName", d.getFullName(), false);
            appendField(sb, "cccd", d.getCccd(), false);
            appendField(sb, "phone", d.getPhone(), false);
            appendField(sb, "password", d.getPassword(), false);
            appendField(sb, "pin", d.getPin(), false);
            appendField(sb, "initialBalance", d.getInitialBalance() != null ? d.getInitialBalance().toPlainString() : "0", false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminUpdateAccountDTO) {
            AdminUpdateAccountDTO d = (AdminUpdateAccountDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "accountId", d.getAccountId(), true);
            appendField(sb, "fullName", d.getFullName(), false);
            appendField(sb, "cccd", d.getCccd(), false);
            appendField(sb, "phone", d.getPhone(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminAccountStatusDTO) {
            AdminAccountStatusDTO d = (AdminAccountStatusDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "accountId", d.getAccountId(), true);
            appendField(sb, "status", d.getStatus(), false);
            appendField(sb, "reason", d.getReason(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminResetPinDTO) {
            AdminResetPinDTO d = (AdminResetPinDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "accountId", d.getAccountId(), true);
            appendField(sb, "newPin", d.getNewPin(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminAdjustBalanceDTO) {
            AdminAdjustBalanceDTO d = (AdminAdjustBalanceDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "accountId", d.getAccountId(), true);
            appendField(sb, "amount", d.getAmount() != null ? d.getAmount().toPlainString() : "0", false);
            appendField(sb, "mode", d.getMode(), false);
            appendField(sb, "reason", d.getReason(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminAccountQueryDTO) {
            AdminAccountQueryDTO d = (AdminAccountQueryDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "keyword", d.getKeyword(), true);
            appendField(sb, "status", d.getStatus(), false);
            sb.append(",\"page\":").append(d.getPage());
            sb.append(",\"pageSize\":").append(d.getPageSize());
            appendField(sb, "sortBy", d.getSortBy(), false);
            appendField(sb, "sortDir", d.getSortDir(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminTransactionQueryDTO) {
            AdminTransactionQueryDTO d = (AdminTransactionQueryDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "accountId", d.getAccountId(), true);
            appendField(sb, "transactionType", d.getTransactionType(), false);
            appendField(sb, "status", d.getStatus(), false);
            appendField(sb, "keyword", d.getKeyword(), false);
            appendField(sb, "fromDate", d.getFromDate() != null ? d.getFromDate().format(DATE_TIME_FORMATTER) : null, false);
            appendField(sb, "toDate", d.getToDate() != null ? d.getToDate().format(DATE_TIME_FORMATTER) : null, false);
            appendField(sb, "minAmount", d.getMinAmount() != null ? d.getMinAmount().toPlainString() : null, false);
            appendField(sb, "maxAmount", d.getMaxAmount() != null ? d.getMaxAmount().toPlainString() : null, false);
            sb.append(",\"page\":").append(d.getPage());
            sb.append(",\"pageSize\":").append(d.getPageSize());
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminTransactionKeyDTO) {
            AdminTransactionKeyDTO d = (AdminTransactionKeyDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "transactionId", d.getTransactionId(), true);
            appendField(sb, "fromAccount", d.getFromAccount(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminAccessLogQueryDTO) {
            AdminAccessLogQueryDTO d = (AdminAccessLogQueryDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "command", d.getCommand(), true);
            appendField(sb, "status", d.getStatus(), false);
            appendField(sb, "keyword", d.getKeyword(), false);
            sb.append(",\"limit\":").append(d.getLimit());
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminContainerActionDTO) {
            AdminContainerActionDTO d = (AdminContainerActionDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "containerName", d.getContainerName(), true);
            appendField(sb, "action", d.getAction(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminTableQueryDTO) {
            AdminTableQueryDTO d = (AdminTableQueryDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "nodeKey", d.getNodeKey(), true);
            appendField(sb, "tableName", d.getTableName(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminCreateUserDTO) {
            AdminCreateUserDTO d = (AdminCreateUserDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "username", d.getUsername(), true);
            appendField(sb, "password", d.getPassword(), false);
            appendField(sb, "fullName", d.getFullName(), false);
            appendField(sb, "role", d.getRole(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminChangePasswordDTO) {
            AdminChangePasswordDTO d = (AdminChangePasswordDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "oldPassword", d.getOldPassword(), true);
            appendField(sb, "newPassword", d.getNewPassword(), false);
            sb.append("}");
            return sb.toString();
        }

        if (obj instanceof AdminUserStatusDTO) {
            AdminUserStatusDTO d = (AdminUserStatusDTO) obj;
            StringBuilder sb = new StringBuilder("{");
            appendField(sb, "adminId", d.getAdminId(), true);
            appendField(sb, "status", d.getStatus(), false);
            sb.append("}");
            return sb.toString();
        }

        return "\"" + escapeJson(obj.toString()) + "\"";
    }

    private static void appendField(StringBuilder sb, String key, String val, boolean first) {
        if (!first) {
            sb.append(",");
        }
        sb.append("\"").append(key).append("\":");
        if (val == null) {
            sb.append("null");
        } else {
            sb.append("\"").append(escapeJson(val)).append("\"");
        }
    }

    public static <T> T fromJson(String json, Class<T> clazz) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        Map<String, String> map = parseJsonToMap(json);

        if (clazz.equals(Request.class)) {
            Request r = new Request();
            r.setRequestId(map.get("requestId"));
            r.setMessageType(MessageType.fromString(map.get("messageType")));
            r.setCommand(Command.fromString(map.get("command")));
            r.setAccountId(map.get("accountId"));
            r.setToken(map.get("token"));
            r.setPayload(map.get("payload"));
            if (map.get("timestamp") != null) {
                try {
                    r.setTimestamp(Long.parseLong(map.get("timestamp")));
                } catch (Exception ignored) {}
            }
            return clazz.cast(r);
        }

        if (clazz.equals(Response.class)) {
            Response r = new Response();
            r.setRequestId(map.get("requestId"));
            r.setMessageType(MessageType.fromString(map.get("messageType")));
            r.setStatus(Status.fromString(map.get("status")));
            r.setMessage(map.get("message"));
            r.setData(map.get("data"));
            r.setToken(map.get("token"));
            r.setServerNodeId(map.get("serverNodeId"));
            if (map.get("timestamp") != null) {
                try {
                    r.setTimestamp(Long.parseLong(map.get("timestamp")));
                } catch (Exception ignored) {}
            }
            return clazz.cast(r);
        }

        if (clazz.equals(Account.class)) {
            Account a = new Account();
            a.setAccountId(map.get("accountId"));
            a.setFullName(map.get("fullName"));
            a.setCccd(map.get("cccd"));
            a.setPhone(map.get("phone"));
            a.setPassword(map.get("password"));
            a.setPin(map.get("pin"));
            if (map.get("balance") != null) {
                try {
                    a.setBalance(new BigDecimal(map.get("balance")));
                } catch (Exception ignored) {}
            }
            a.setStatus(map.get("status"));
            if (map.get("createdAt") != null) {
                try {
                    a.setCreatedAt(LocalDateTime.parse(map.get("createdAt"), DATE_TIME_FORMATTER));
                } catch (Exception ignored) {}
            }
            return clazz.cast(a);
        }

        if (clazz.equals(Transaction.class)) {
            Transaction t = new Transaction();
            t.setTransactionId(map.get("transactionId"));
            t.setFromAccount(map.get("fromAccount"));
            t.setToAccount(map.get("toAccount"));
            if (map.get("amount") != null) {
                try {
                    t.setAmount(new BigDecimal(map.get("amount")));
                } catch (Exception ignored) {}
            }
            t.setTransactionType(map.get("transactionType"));
            t.setStatus(map.get("status"));
            t.setDescription(map.get("description"));
            t.setCounterpartyName(map.get("counterpartyName"));
            if (map.get("createdAt") != null) {
                try {
                    t.setCreatedAt(LocalDateTime.parse(map.get("createdAt"), DATE_TIME_FORMATTER));
                } catch (Exception ignored) {}
            }
            return clazz.cast(t);
        }

        if (clazz.equals(LoginDTO.class)) {
            LoginDTO d = new LoginDTO();
            d.setCccd(map.get("cccd"));
            d.setPassword(map.get("password"));
            return clazz.cast(d);
        }

        if (clazz.equals(RegisterDTO.class)) {
            RegisterDTO d = new RegisterDTO();
            d.setAccountId(map.get("accountId"));
            d.setFullName(map.get("fullName"));
            d.setCccd(map.get("cccd"));
            d.setPhone(map.get("phone"));
            d.setPassword(map.get("password"));
            d.setPin(map.get("pin"));
            return clazz.cast(d);
        }

        if (clazz.equals(TransferDTO.class)) {
            TransferDTO d = new TransferDTO();
            d.setToAccount(map.get("toAccount"));
            if (map.get("amount") != null) {
                try {
                    d.setAmount(new BigDecimal(map.get("amount")));
                } catch (Exception ignored) {}
            }
            d.setPin(map.get("pin"));
            d.setDescription(map.get("description"));
            return clazz.cast(d);
        }

        if (clazz.equals(CashDTO.class)) {
            CashDTO d = new CashDTO();
            d.setAmount(parseBigDecimal(map.get("amount")));
            d.setPin(map.get("pin"));
            d.setDescription(map.get("description"));
            return clazz.cast(d);
        }

        // ===== DTO quản trị (admin-server) =====
        if (clazz.equals(AdminUser.class)) {
            return clazz.cast(mapAdminUser(map));
        }

        if (clazz.equals(AdminLoginDTO.class)) {
            AdminLoginDTO d = new AdminLoginDTO();
            d.setUsername(map.get("username"));
            d.setPassword(map.get("password"));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminCreateAccountDTO.class)) {
            AdminCreateAccountDTO d = new AdminCreateAccountDTO();
            d.setAccountId(map.get("accountId"));
            d.setFullName(map.get("fullName"));
            d.setCccd(map.get("cccd"));
            d.setPhone(map.get("phone"));
            d.setPassword(map.get("password"));
            d.setPin(map.get("pin"));
            d.setInitialBalance(parseBigDecimal(map.get("initialBalance")));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminUpdateAccountDTO.class)) {
            AdminUpdateAccountDTO d = new AdminUpdateAccountDTO();
            d.setAccountId(map.get("accountId"));
            d.setFullName(map.get("fullName"));
            d.setCccd(map.get("cccd"));
            d.setPhone(map.get("phone"));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminAccountStatusDTO.class)) {
            AdminAccountStatusDTO d = new AdminAccountStatusDTO();
            d.setAccountId(map.get("accountId"));
            d.setStatus(map.get("status"));
            d.setReason(map.get("reason"));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminResetPinDTO.class)) {
            AdminResetPinDTO d = new AdminResetPinDTO();
            d.setAccountId(map.get("accountId"));
            d.setNewPin(map.get("newPin"));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminAdjustBalanceDTO.class)) {
            AdminAdjustBalanceDTO d = new AdminAdjustBalanceDTO();
            d.setAccountId(map.get("accountId"));
            d.setAmount(parseBigDecimal(map.get("amount")));
            d.setMode(map.get("mode"));
            d.setReason(map.get("reason"));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminAccountQueryDTO.class)) {
            AdminAccountQueryDTO d = new AdminAccountQueryDTO();
            d.setKeyword(map.get("keyword"));
            d.setStatus(map.get("status"));
            d.setPage(parseInt(map.get("page"), 1));
            d.setPageSize(parseInt(map.get("pageSize"), 20));
            d.setSortBy(map.get("sortBy") != null ? map.get("sortBy") : "created_at");
            d.setSortDir(map.get("sortDir") != null ? map.get("sortDir") : "DESC");
            return clazz.cast(d);
        }

        if (clazz.equals(AdminTransactionQueryDTO.class)) {
            AdminTransactionQueryDTO d = new AdminTransactionQueryDTO();
            d.setAccountId(map.get("accountId"));
            d.setTransactionType(map.get("transactionType"));
            d.setStatus(map.get("status"));
            d.setKeyword(map.get("keyword"));
            d.setFromDate(parseDateTime(map.get("fromDate")));
            d.setToDate(parseDateTime(map.get("toDate")));
            d.setMinAmount(parseBigDecimal(map.get("minAmount")));
            d.setMaxAmount(parseBigDecimal(map.get("maxAmount")));
            d.setPage(parseInt(map.get("page"), 1));
            d.setPageSize(parseInt(map.get("pageSize"), 20));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminTransactionKeyDTO.class)) {
            AdminTransactionKeyDTO d = new AdminTransactionKeyDTO();
            d.setTransactionId(map.get("transactionId"));
            d.setFromAccount(map.get("fromAccount"));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminAccessLogQueryDTO.class)) {
            AdminAccessLogQueryDTO d = new AdminAccessLogQueryDTO();
            d.setLimit(parseInt(map.get("limit"), 100));
            d.setCommand(map.get("command"));
            d.setStatus(map.get("status"));
            d.setKeyword(map.get("keyword"));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminContainerActionDTO.class)) {
            AdminContainerActionDTO d = new AdminContainerActionDTO();
            d.setContainerName(map.get("containerName"));
            d.setAction(map.get("action"));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminTableQueryDTO.class)) {
            AdminTableQueryDTO d = new AdminTableQueryDTO();
            d.setNodeKey(map.get("nodeKey"));
            d.setTableName(map.get("tableName"));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminCreateUserDTO.class)) {
            AdminCreateUserDTO d = new AdminCreateUserDTO();
            d.setUsername(map.get("username"));
            d.setPassword(map.get("password"));
            d.setFullName(map.get("fullName"));
            if (map.get("role") != null) {
                d.setRole(map.get("role"));
            }
            return clazz.cast(d);
        }

        if (clazz.equals(AdminChangePasswordDTO.class)) {
            AdminChangePasswordDTO d = new AdminChangePasswordDTO();
            d.setOldPassword(map.get("oldPassword"));
            d.setNewPassword(map.get("newPassword"));
            return clazz.cast(d);
        }

        if (clazz.equals(AdminUserStatusDTO.class)) {
            AdminUserStatusDTO d = new AdminUserStatusDTO();
            d.setAdminId(map.get("adminId"));
            d.setStatus(map.get("status"));
            return clazz.cast(d);
        }

        return null;
    }

    public static Map<String, String> parseJsonToMap(String json) {
        Map<String, String> map = new HashMap<>();
        if (json == null) return map;
        String trimmed = json.trim();
        if (trimmed.startsWith("{")) trimmed = trimmed.substring(1);
        if (trimmed.endsWith("}")) trimmed = trimmed.substring(0, trimmed.length() - 1);

        boolean inQuotes = false;
        boolean escape = false;
        StringBuilder currentKey = new StringBuilder();
        StringBuilder currentValue = new StringBuilder();
        boolean parsingKey = true;

        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);

            if (escape) {
                if (parsingKey) currentKey.append(c);
                else currentValue.append(c);
                escape = false;
                continue;
            }

            if (c == '\\') {
                escape = true;
                continue;
            }

            if (c == '\"') {
                inQuotes = !inQuotes;
                continue;
            }

            if (!inQuotes) {
                if (c == ':') {
                    parsingKey = false;
                    continue;
                } else if (c == ',') {
                    storeEntry(map, currentKey, currentValue);
                    currentKey.setLength(0);
                    currentValue.setLength(0);
                    parsingKey = true;
                    continue;
                }
            }

            if (parsingKey) {
                if (!Character.isWhitespace(c) || inQuotes) {
                    currentKey.append(c);
                }
            } else {
                currentValue.append(c);
            }
        }

        storeEntry(map, currentKey, currentValue);
        return map;
    }

    private static void storeEntry(Map<String, String> map, StringBuilder keySb, StringBuilder valSb) {
        String key = keySb.toString().trim();
        String val = valSb.toString().trim();
        if (!key.isEmpty()) {
            if ("null".equalsIgnoreCase(val)) {
                map.put(key, null);
            } else {
                map.put(key, unescapeJson(val));
            }
        }
    }

    public static String toTransactionListJson(java.util.List<Transaction> list) {
        if (list == null || list.isEmpty()) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(toJson(list.get(i)));
        }
        sb.append("]");
        return sb.toString();
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\b", "\\b")
                .replace("\f", "\\f")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private static String unescapeJson(String s) {
        if (s == null) return null;
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) {
            s = s.substring(1, s.length() - 1);
        }
        return s.replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t");
    }

    /**
     * Serialize AdminUser an toàn (không bao gồm mật khẩu / hash).
     */
    public static String toAdminUserJson(AdminUser u) {
        if (u == null) return "null";
        StringBuilder sb = new StringBuilder("{");
        appendField(sb, "adminId", u.getAdminId(), true);
        appendField(sb, "username", u.getUsername(), false);
        appendField(sb, "fullName", u.getFullName(), false);
        appendField(sb, "role", u.getRole(), false);
        appendField(sb, "status", u.getStatus(), false);
        appendField(sb, "createdAt", u.getCreatedAt() != null ? u.getCreatedAt().format(DATE_TIME_FORMATTER) : null, false);
        appendField(sb, "lastLoginAt", u.getLastLoginAt() != null ? u.getLastLoginAt().format(DATE_TIME_FORMATTER) : null, false);
        sb.append("}");
        return sb.toString();
    }

    public static String toAdminUserListJson(List<AdminUser> users) {
        if (users == null || users.isEmpty()) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < users.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(toAdminUserJson(users.get(i)));
        }
        sb.append("]");
        return sb.toString();
    }

    /**
     * Serialize tài khoản khách hàng kèm đầy đủ trạng thái khóa/PIN cho admin console.
     * Không bao giờ trả về password/pin.
     */
    public static String toAdminAccountJson(Account a) {
        if (a == null) return "null";
        StringBuilder sb = new StringBuilder("{");
        appendField(sb, "accountId", a.getAccountId(), true);
        appendField(sb, "fullName", a.getFullName(), false);
        appendField(sb, "cccd", a.getCccd(), false);
        appendField(sb, "phone", a.getPhone(), false);
        appendField(sb, "balance", a.getBalance() != null ? a.getBalance().toPlainString() : "0", false);
        appendField(sb, "status", a.getStatus(), false);
        appendField(sb, "createdAt", a.getCreatedAt() != null ? a.getCreatedAt().format(DATE_TIME_FORMATTER) : null, false);
        sb.append(",\"failedPinAttempts\":").append(a.getFailedPinAttempts());
        appendField(sb, "pinLockedUntil", a.getPinLockedUntil() != null ? a.getPinLockedUntil().format(DATE_TIME_FORMATTER) : null, false);
        sb.append(",\"failedLoginAttempts\":").append(a.getFailedLoginAttempts());
        appendField(sb, "loginLockedUntil", a.getLoginLockedUntil() != null ? a.getLoginLockedUntil().format(DATE_TIME_FORMATTER) : null, false);
        sb.append("}");
        return sb.toString();
    }

    public static String toAdminAccountListJson(List<Account> accounts) {
        if (accounts == null || accounts.isEmpty()) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < accounts.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(toAdminAccountJson(accounts.get(i)));
        }
        sb.append("]");
        return sb.toString();
    }

    /**
     * Serialize một map phẳng (metric/value, node/cluster/status...) thành JSON object.
     */
    public static String toMapJson(Map<String, String> map) {
        if (map == null) return "null";
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> entry : map.entrySet()) {
            appendField(sb, entry.getKey(), entry.getValue(), first);
            first = false;
        }
        sb.append("}");
        return sb.toString();
    }

    public static String toMapListJson(List<Map<String, String>> list) {
        if (list == null || list.isEmpty()) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(toMapJson(list.get(i)));
        }
        sb.append("]");
        return sb.toString();
    }

    /**
     * Tách JSON array thành danh sách phần tử JSON (giữ nguyên từng object/array con).
     */
    public static List<String> parseJsonArray(String json) {
        List<String> items = new ArrayList<>();
        if (json == null) return items;
        String s = json.trim();
        if (!s.startsWith("[")) return items;
        if (s.endsWith("]")) s = s.substring(1, s.length() - 1);

        StringBuilder current = new StringBuilder();
        int depth = 0;
        boolean inQuotes = false;
        boolean escape = false;

        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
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
                if (c == '{' || c == '[') {
                    depth++;
                    current.append(c);
                    continue;
                }
                if (c == '}' || c == ']') {
                    depth--;
                    current.append(c);
                    continue;
                }
                if (c == ',' && depth == 0) {
                    String item = current.toString().trim();
                    if (!item.isEmpty()) items.add(item);
                    current.setLength(0);
                    continue;
                }
            }
            current.append(c);
        }

        String last = current.toString().trim();
        if (!last.isEmpty()) items.add(last);
        return items;
    }

    private static AdminUser mapAdminUser(Map<String, String> map) {
        AdminUser u = new AdminUser();
        u.setAdminId(map.get("adminId"));
        u.setUsername(map.get("username"));
        u.setPassword(map.get("password"));
        u.setFullName(map.get("fullName"));
        u.setRole(map.get("role"));
        u.setStatus(map.get("status"));
        u.setCreatedAt(parseDateTime(map.get("createdAt")));
        u.setLastLoginAt(parseDateTime(map.get("lastLoginAt")));
        return u;
    }

    private static BigDecimal parseBigDecimal(String value) {
        if (value == null || value.trim().isEmpty()) return null;
        try {
            return new BigDecimal(value.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int parseInt(String value, int defaultValue) {
        if (value == null || value.trim().isEmpty()) return defaultValue;
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception ignored) {
            return defaultValue;
        }
    }

    private static LocalDateTime parseDateTime(String value) {
        if (value == null || value.trim().isEmpty()) return null;
        String v = value.trim();
        try {
            return LocalDateTime.parse(v, DATE_TIME_FORMATTER);
        } catch (Exception ignored) {}
        try {
            return LocalDate.parse(v).atStartOfDay();
        } catch (Exception ignored) {}
        return null;
    }
}
