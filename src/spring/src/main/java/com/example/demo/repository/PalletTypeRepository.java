package com.example.demo.repository;

import com.example.demo.domain.PalletType;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PalletTypeRepository extends JpaRepository<PalletType, Long> {
}
