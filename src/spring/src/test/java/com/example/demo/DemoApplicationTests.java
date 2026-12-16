package com.example.demo;

import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.PalletTypeRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class DemoApplicationTests {

	@Autowired PalletTypeRepository palletTypeRepository;
	@Autowired DestinationRepository destinationRepository;

	@Test
	void contextLoadsAndSeedsReferenceData() {
		assertThat(palletTypeRepository.findAll())
				.singleElement()
				.satisfies(p -> assertThat(p.getMaxStackHeightCm()).isEqualByComparingTo("135.0"));
		assertThat(destinationRepository.findAll())
				.extracting(d -> d.getCode())
				.containsExactlyInAnyOrder("A", "B", "C", "D");
	}

}
