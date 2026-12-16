package com.example.demo.common;

import lombok.Getter;
import org.springframework.http.HttpStatus;

import java.util.Map;

/** Error returned to clients as {@link ErrorResponse}. Codes follow openapi.yaml. */
@Getter
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> details;

    public ApiException(HttpStatus status, String code, String message, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    public static ApiException notFound(String code, String message, Map<String, Object> details) {
        return new ApiException(HttpStatus.NOT_FOUND, code, message, details);
    }
}
