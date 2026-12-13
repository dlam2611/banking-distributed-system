package dto.admin;

/**
 * Payload điều khiển container hạ tầng (start/stop/restart) từ admin console.
 */
public class AdminContainerActionDTO {

    private String containerName;
    private String action;

    public AdminContainerActionDTO() {
    }

    public AdminContainerActionDTO(String containerName, String action) {
        this.containerName = containerName;
        this.action = action;
    }

    public String getContainerName() {
        return containerName;
    }

    public void setContainerName(String containerName) {
        this.containerName = containerName;
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }
}
