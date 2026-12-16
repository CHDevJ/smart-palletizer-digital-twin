package com.example.demo.dev;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Development / demo tools. Disable with dt.dev-tools.enabled=false. */
@RestController
@RequestMapping("/api/v1/dev")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "dt.dev-tools.enabled", havingValue = "true", matchIfMissing = true)
public class DevController {

    private final VirtualBoxGenerator virtualBoxGenerator;

    public record VirtualBoxRequest(
            @NotBlank String destinationCode,
            @Min(1) @Max(100) int count,
            Long seed,
            @DecimalMin("0.0") @DecimalMax("1.0") Double mismatchRate) {
    }

    /** Puts virtual boxes into a destination buffer as if they had been measured. */
    @PostMapping("/virtual-boxes")
    @ResponseStatus(HttpStatus.CREATED)
    public VirtualBoxGenerator.Result createVirtualBoxes(@Valid @RequestBody VirtualBoxRequest request) {
        double mismatchRate = request.mismatchRate() == null ? 0.1 : request.mismatchRate();
        return virtualBoxGenerator.generate(new VirtualBoxGenerator.Request(
                request.destinationCode(), request.count(), request.seed(), mismatchRate));
    }
}
