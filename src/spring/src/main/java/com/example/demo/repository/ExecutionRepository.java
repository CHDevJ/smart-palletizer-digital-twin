package com.example.demo.repository;

import com.example.demo.domain.Execution;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ExecutionRepository extends JpaRepository<Execution, Long> {

    Optional<Execution> findByLoadJobId(Long loadJobId);
}
