package com.example.demo.unreal;

import lombok.Getter;

/** Error returned to Unreal in an ack (ok: false). The message must be ASCII: Unreal cuts Korean text. */
@Getter
public class UnrealException extends RuntimeException {

    private final String code;

    public UnrealException(String code, String message) {
        super(message);
        this.code = code;
    }
}
