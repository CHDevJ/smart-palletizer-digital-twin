package com.example.demo.destination;

import com.example.demo.destination.DestinationDtos.DestinationCreate;
import com.example.demo.destination.DestinationDtos.DestinationList;
import com.example.demo.destination.DestinationDtos.DestinationUpdate;
import com.example.demo.destination.DestinationDtos.DestinationView;
import com.example.demo.destination.DestinationDtos.PalletTypeList;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class DestinationController {

    private final DestinationService destinationService;

    @GetMapping("/destinations")
    public DestinationList list() {
        return destinationService.list();
    }

    @PostMapping("/destinations")
    @ResponseStatus(HttpStatus.CREATED)
    public DestinationView create(@Valid @RequestBody DestinationCreate request) {
        return destinationService.create(request);
    }

    @PatchMapping("/destinations/{destinationId}")
    public DestinationView update(@PathVariable long destinationId, @Valid @RequestBody DestinationUpdate request) {
        return destinationService.update(destinationId, request);
    }

    @GetMapping("/pallet-types")
    public PalletTypeList palletTypes() {
        return destinationService.palletTypes();
    }
}
