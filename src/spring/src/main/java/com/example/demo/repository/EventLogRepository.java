package com.example.demo.repository;

import com.example.demo.domain.EventLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;

public interface EventLogRepository extends JpaRepository<EventLog, Long> {

    /** Events without a destination match every destinationId, as on GET /stream. Newest first. */
    @Query("""
            select e from EventLog e
            where e.at >= :from and e.at < :to
              and (:destinationId is null or e.destinationId is null or e.destinationId = :destinationId)
              and (:type is null or e.type = :type)
              and lower(e.data) like :pattern
            order by e.id desc
            """)
    Page<EventLog> search(@Param("from") OffsetDateTime from,
                          @Param("to") OffsetDateTime to,
                          @Param("destinationId") Long destinationId,
                          @Param("type") String type,
                          @Param("pattern") String pattern,
                          Pageable pageable);
}
