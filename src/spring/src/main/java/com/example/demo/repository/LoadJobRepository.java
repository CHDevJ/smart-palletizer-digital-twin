package com.example.demo.repository;

import com.example.demo.domain.LoadJob;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface LoadJobRepository extends JpaRepository<LoadJob, Long> {

    List<LoadJob> findByDestinationIdOrderByCreatedAtDesc(Long destinationId);
}
