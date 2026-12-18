package com.example.demo.repository;

import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Collection;
import java.util.Optional;

public interface LoadJobRepository extends JpaRepository<LoadJob, Long> {

    /** Row lock so confirm and cancel on the same job run one at a time. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<LoadJob> findWithLockById(Long id);

    List<LoadJob> findByStatusIn(Collection<LoadJobStatus> statuses);

    List<LoadJob> findByDestinationIdOrderByCreatedAtDesc(Long destinationId);

    @Query("""
            select j from LoadJob j
            where (:status is null or j.status = :status)
              and (:destinationId is null or j.destination.id = :destinationId)
            order by j.createdAt desc, j.id desc
            """)
    Page<LoadJob> search(@Param("status") LoadJobStatus status,
                         @Param("destinationId") Long destinationId,
                         Pageable pageable);
}
