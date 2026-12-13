package dto.admin;

/**
 * Bộ lọc log truy cập / log thao tác admin.
 */
public class AdminAccessLogQueryDTO {

    private int limit = 100;
    private String command;
    private String status;
    private String keyword;

    public AdminAccessLogQueryDTO() {
    }

    public int getLimit() {
        return limit;
    }

    public void setLimit(int limit) {
        this.limit = limit;
    }

    public String getCommand() {
        return command;
    }

    public void setCommand(String command) {
        this.command = command;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getKeyword() {
        return keyword;
    }

    public void setKeyword(String keyword) {
        this.keyword = keyword;
    }
}
