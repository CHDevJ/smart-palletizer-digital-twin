package com.example.demo.algorithm;

import lombok.Getter;

/**
 * Algorithm server call failed. {@code code} is the server's error code
 * (PLAN_INFEASIBLE, MODEL_NOT_READY, VALIDATION_ERROR) or ALGORITHM_TIMEOUT / ALGORITHM_UNAVAILABLE.
 */
@Getter
public class AlgorithmException extends RuntimeException {

    private final String code;

    public AlgorithmException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public AlgorithmException(String code, String message) {
        this(code, message, null);
    }
}
