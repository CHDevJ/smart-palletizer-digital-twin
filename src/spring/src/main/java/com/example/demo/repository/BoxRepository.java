package com.example.demo.repository;

import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BoxRepository extends JpaRepository<Box, Long> {

    long countByDestinationIdAndStatus(Long destinationId, BoxStatus status);

    List<Box> findByDestinationIdAndStatusOrderByMeasuredAtAscIdAsc(Long destinationId, BoxStatus status);

    @EntityGraph(attributePaths = "shipment")
    List<Box> findByLoadJobIdOrderByIdAsc(Long loadJobId);

    long countByLoadJobId(Long loadJobId);
}
