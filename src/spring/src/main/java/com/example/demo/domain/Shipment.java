package com.example.demo.domain;

import jakarta.persistence.AttributeOverride;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.Set;

/** QR info registered via POST /shipments. Linked to measurements by tracking number. */
@Entity
@Table(name = "shipment")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Shipment {

    /** 12-digit tracking number (virtual). */
    @Id
    @Column(name = "tracking_no", length = 12)
    private String trackingNo;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "destination_id", nullable = false)
    private Destination destination;

    /** Declared size on the QR. */
    @Embedded
    @AttributeOverride(name = "w", column = @Column(name = "nominal_w", nullable = false, precision = 5, scale = 1))
    @AttributeOverride(name = "d", column = @Column(name = "nominal_d", nullable = false, precision = 5, scale = 1))
    @AttributeOverride(name = "h", column = @Column(name = "nominal_h", nullable = false, precision = 5, scale = 1))
    private SizeCm nominal;

    @Column(name = "weight_kg", precision = 6, scale = 2)
    private BigDecimal weightKg;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "shipment_handling", joinColumns = @JoinColumn(name = "tracking_no"))
    @Enumerated(EnumType.STRING)
    @Column(name = "handling", length = 20)
    private Set<Handling> handling = EnumSet.noneOf(Handling.class);

    @Column(length = 200)
    private String contents;

    @Column(name = "registered_at", nullable = false)
    private OffsetDateTime registeredAt;

    public Shipment(String trackingNo, Destination destination, SizeCm nominal, BigDecimal weightKg,
                    Set<Handling> handling, String contents) {
        this.trackingNo = trackingNo;
        this.destination = destination;
        this.nominal = nominal;
        this.weightKg = weightKg;
        if (handling != null) this.handling.addAll(handling);
        this.contents = contents;
        this.registeredAt = OffsetDateTime.now();
    }
}
