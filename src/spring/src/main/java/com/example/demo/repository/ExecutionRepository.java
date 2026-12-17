package com.example.demo.repository;

import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ExecutionRepository extends JpaRepository<Execution, Long> {

    Optional<Execution> findByLoadJobId(Long loadJobId);

    @Query("""
            select e from Execution e
            where (:status is null or e.status = :status)
              and (:destinationId is null or e.loadJob.destination.id = :destinationId)
            order by e.id desc
            """)
    Page<Execution> search(@Param("status") ExecutionStatus status,
                           @Param("destinationId") Long destinationId,
                           Pageable pageable);
}
