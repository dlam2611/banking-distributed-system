package dto.admin;

/**
 * Yêu cầu đọc dữ liệu một bảng trên một node cụ thể (Data Inspector).
 */
public class AdminTableQueryDTO {

    private String nodeKey;
    private String tableName;

    public AdminTableQueryDTO() {
    }

    public AdminTableQueryDTO(String nodeKey, String tableName) {
        this.nodeKey = nodeKey;
        this.tableName = tableName;
    }

    public String getNodeKey() {
        return nodeKey;
    }

    public void setNodeKey(String nodeKey) {
        this.nodeKey = nodeKey;
    }

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }
}
