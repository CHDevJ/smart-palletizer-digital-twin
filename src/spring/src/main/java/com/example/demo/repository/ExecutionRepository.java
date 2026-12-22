package com.example.demo.repository;

import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ExecutionRepository extends JpaRepository<Execution, Long> {

    List<Execution> findByLoadJobIdOrderByPalletSeqAsc(Long loadJobId);

    Optional<Execution> findTopByPalletIdStartingWithOrderByPalletIdDesc(String prefix);

    /** Highest pallet number under this ID prefix ({@link Execution#palletIdPrefix}), 0 when there is none. */
    default int lastPalletNumber(String prefix) {
        return findTopByPalletIdStartingWithOrderByPalletIdDesc(prefix)
                .map(e -> Integer.parseInt(e.getPalletId().substring(prefix.length()))).orElse(0);
    }

    /** Not by id: a pallet added while loading (DT-75) has a higher id than those of jobs confirmed later. */
    List<Execution> findByStatusInOrderByLoadJobConfirmedAtAscIdAsc(Collection<ExecutionStatus> statuses);

    @Query("select e.loadJob.id from Execution e where e.id = :id")
    Optional<Long> findLoadJobIdById(@Param("id") Long id);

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
