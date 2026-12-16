package com.example.demo.repository;

import com.example.demo.domain.Plan;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface PlanRepository extends JpaRepository<Plan, Long> {

    List<Plan> findByLoadJobIdOrderByStrategyAsc(Long loadJobId);
}
