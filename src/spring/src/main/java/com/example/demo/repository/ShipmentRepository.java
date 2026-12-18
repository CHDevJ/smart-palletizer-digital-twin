package com.example.demo.repository;

import com.example.demo.domain.Shipment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ShipmentRepository extends JpaRepository<Shipment, String> {

    @Query("""
            select s from Shipment s
            where (:destinationCode is null or s.destination.code = :destinationCode)
            order by s.registeredAt desc, s.trackingNo desc
            """)
    Page<Shipment> search(@Param("destinationCode") String destinationCode, Pageable pageable);
}
