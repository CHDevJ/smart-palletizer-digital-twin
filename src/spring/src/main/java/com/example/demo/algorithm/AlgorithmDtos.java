package com.example.demo.algorithm;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;

/** Request/response bodies of the algorithm server (openapi-algorithm.yaml, snake_case). */
public final class AlgorithmDtos {

    private AlgorithmDtos() {
    }

    /** @param fixed boxes that keep their spot on the pallet; the algorithm plans around them (re-plan, DT-34) */
    public record PlanRequest(
            @JsonProperty("load_job_id") long loadJobId,
            Pallet pallet,
            List<BoxIn> boxes,
            List<String> modes,
            List<FixedBox> fixed) {

        public PlanRequest(long loadJobId, Pallet pallet, List<BoxIn> boxes, List<String> modes) {
            this(loadJobId, pallet, boxes, modes, List.of());
        }
    }

    /** Left-front-bottom corner and size after rotation, cm. */
    public record FixedBox(
            @JsonProperty("box_id") long boxId,
            BigDecimal x, BigDecimal y, BigDecimal z,
            BigDecimal w, BigDecimal l, BigDecimal h) {
    }

    public record Pallet(
            BigDecimal length,
            BigDecimal width,
            @JsonProperty("max_height") BigDecimal maxHeight) {
    }

    public record BoxIn(
            @JsonProperty("box_id") long boxId,
            BigDecimal w,
            BigDecimal l,
            BigDecimal h,
            @JsonProperty("weight_kg") BigDecimal weightKg,
            List<String> handling) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PlanResponse(
            @JsonProperty("load_job_id") long loadJobId,
            List<Plan> plans) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Plan(
            String mode,
            List<Placement> placements,
            @JsonProperty("unplaced_box_ids") List<Long> unplacedBoxIds,
            Metrics metrics,
            @JsonProperty("pallet_full") boolean palletFull) {
    }

    /** x, y, z is the box's left-front-bottom corner; w, l, h already reflect rotation. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Placement(
            int order,
            @JsonProperty("box_id") long boxId,
            double x, double y, double z,
            double w, double l, double h,
            int rot) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Metrics(
            double fill,
            double height,
            @JsonProperty("support_min") double supportMin,
            @JsonProperty("com_offset") double comOffset,
            @JsonProperty("stability_score") int stabilityScore) {
    }
}
