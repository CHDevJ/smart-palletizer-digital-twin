package com.example.demo.repository;

import com.example.demo.domain.Destination;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DestinationRepository extends JpaRepository<Destination, Long> {

    Optional<Destination> findByCode(String code);
}
