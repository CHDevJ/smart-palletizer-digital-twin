package com.example.demo.repository;

import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface BoxRepository extends JpaRepository<Box, Long> {

    long countByDestinationIdAndStatus(Long destinationId, BoxStatus status);

    List<Box> findByDestinationIdAndStatusOrderByMeasuredAtAsc(Long destinationId, BoxStatus status);

    List<Box> findByLoadJobId(Long loadJobId);
}
