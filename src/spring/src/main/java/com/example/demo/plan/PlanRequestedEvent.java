package com.example.demo.plan;

/** Published when plans are requested for a load job; handled after the transaction commits. */
public record PlanRequestedEvent(long loadJobId, int requestNo) {
}
