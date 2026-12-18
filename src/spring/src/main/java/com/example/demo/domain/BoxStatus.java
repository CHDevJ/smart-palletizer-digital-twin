package com.example.demo.domain;

public enum BoxStatus {
    /** Registered from QR info, not measured yet. */
    EXPECTED,
    BUFFERED, PLACED, FAILED, REMEASURE_WAITING, REJECTED
}
