package com.example.demo.config;

import com.example.demo.domain.Destination;
import com.example.demo.domain.PalletType;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.PalletTypeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * Seeds reference data on an empty DB (decisions 12-15, 12-16):
 * pallet 110 x 110cm, 150cm total incl. 15cm deck -> 135cm stack limit; destinations A~D.
 * Destination names are placeholders until the country names are decided.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InitialDataLoader implements ApplicationRunner {

    static final List<String> DESTINATION_CODES = List.of("A", "B", "C", "D");
    static final int DEFAULT_BUFFER_CAPACITY = 10;

    private final PalletTypeRepository palletTypeRepository;
    private final DestinationRepository destinationRepository;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (palletTypeRepository.count() > 0 || destinationRepository.count() > 0) {
            return;
        }
        PalletType pallet = palletTypeRepository.save(new PalletType(
                "110x110 표준",
                new BigDecimal("110.0"),
                new BigDecimal("110.0"),
                new BigDecimal("15.0"),
                new BigDecimal("135.0")));

        for (String code : DESTINATION_CODES) {
            destinationRepository.save(new Destination(code, "도착지 " + code, DEFAULT_BUFFER_CAPACITY, pallet));
        }
        log.info("Seeded pallet type and destinations {}", DESTINATION_CODES);
    }
}
