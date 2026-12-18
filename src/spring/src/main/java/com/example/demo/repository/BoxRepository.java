package com.example.demo.repository;

import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface BoxRepository extends JpaRepository<Box, Long> {

    long countByDestinationIdAndStatus(Long destinationId, BoxStatus status);

    List<Box> findByDestinationIdAndStatusOrderByMeasuredAtAscIdAsc(Long destinationId, BoxStatus status);

    @EntityGraph(attributePaths = "shipment")
    List<Box> findByLoadJobIdOrderByIdAsc(Long loadJobId);

    /** Boxes no simulation has taken yet. */
    List<Box> findByDestinationIdAndLoadJobIsNullAndStatusInOrderByIdAsc(Long destinationId,
                                                                        Collection<BoxStatus> statuses);

    long countByLoadJobId(Long loadJobId);

    /** Latest measurement of a tracking number (one box per tracking number in practice). */
    Optional<Box> findFirstByShipmentTrackingNoOrderByIdDesc(String trackingNo);

    @EntityGraph(attributePaths = {"shipment", "destination"})
    @Query("""
            select b from Box b
            where (:status is null or b.status = :status)
              and (:destinationId is null or b.destination.id = :destinationId)
            order by b.measuredAt desc, b.id desc
            """)
    Page<Box> search(@Param("status") BoxStatus status,
                     @Param("destinationId") Long destinationId,
                     Pageable pageable);
}
