package service;

import protocol.Status;

/**
 * Kết quả xử lý nghiệp vụ ở tầng service.
 * Copy style từ module server (service/ServiceResult) để handler map sang Response.
 */
public class ServiceResult {

    private final boolean success;
    private final Status status;
    private final String message;
    private final String data;
    private final String token;

    public ServiceResult(boolean success, Status status, String message, String data, String token) {
        this.success = success;
        this.status = status;
        this.message = message;
        this.data = data;
        this.token = token;
    }

    public ServiceResult(boolean success, Status status, String message, String data) {
        this(success, status, message, data, null);
    }

    public static ServiceResult success(String message, String data) {
        return new ServiceResult(true, Status.SUCCESS, message, data, null);
    }

    public static ServiceResult success(String message, String data, String token) {
        return new ServiceResult(true, Status.SUCCESS, message, data, token);
    }

    public static ServiceResult error(Status status, String message) {
        return new ServiceResult(false, status, message, null, null);
    }

    public boolean isSuccess() {
        return success;
    }

    public Status getStatus() {
        return status;
    }

    public String getMessage() {
        return message;
    }

    public String getData() {
        return data;
    }

    public String getToken() {
        return token;
    }
}
