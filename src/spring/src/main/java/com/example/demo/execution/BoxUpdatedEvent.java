package com.example.demo.execution;

/** A box of this load job was measured, rejected or excluded (DT-71). */
public record BoxUpdatedEvent(long loadJobId) {
}
