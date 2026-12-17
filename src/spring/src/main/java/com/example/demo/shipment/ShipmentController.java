package com.example.demo.shipment;

import com.example.demo.common.PageResponse;
import com.example.demo.shipment.ShipmentDtos.CreateShipmentsRequest;
import com.example.demo.shipment.ShipmentDtos.CreateShipmentsResponse;
import com.example.demo.shipment.ShipmentDtos.ShipmentView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/shipments")
@RequiredArgsConstructor
public class ShipmentController {

    private final ShipmentService shipmentService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreateShipmentsResponse create(@Valid @RequestBody CreateShipmentsRequest request) {
        return new CreateShipmentsResponse(shipmentService.create(request));
    }

    @GetMapping
    public PageResponse<ShipmentView> list(@RequestParam(required = false) String destinationCode,
                                           @RequestParam(defaultValue = "1") @Min(1) int page,
                                           @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return shipmentService.list(destinationCode, page, size);
    }

    @GetMapping("/{trackingNo}")
    public ShipmentView get(@PathVariable String trackingNo) {
        return shipmentService.get(trackingNo);
    }
}
