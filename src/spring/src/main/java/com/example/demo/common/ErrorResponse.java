package com.example.demo.common;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/** {"error": {"code", "message", "details"}} as in openapi.yaml. */
public record ErrorResponse(Body error) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Body(String code, String message, Map<String, Object> details) {
    }

    public static ErrorResponse of(String code, String message, Map<String, Object> details) {
        return new ErrorResponse(new Body(code, message, details));
    }
}
