package com.example.demo.shipment;

import com.example.demo.common.ApiException;
import com.example.demo.common.PageResponse;
import com.example.demo.domain.Box;
import com.example.demo.domain.Destination;
import com.example.demo.domain.Shipment;
import com.example.demo.repository.BoxRepository;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.ShipmentRepository;
import com.example.demo.shipment.ShipmentDtos.CreateShipmentsRequest;
import com.example.demo.shipment.ShipmentDtos.CreateShipmentsResponse;
import com.example.demo.shipment.ShipmentDtos.CreatedBox;
import com.example.demo.shipment.ShipmentDtos.ShipmentCreate;
import com.example.demo.shipment.ShipmentDtos.ShipmentView;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** QR info registered ahead of measurement. All items of one request are saved or none. */
@Service
@RequiredArgsConstructor
public class ShipmentService {

    private final ShipmentRepository shipmentRepository;
    private final DestinationRepository destinationRepository;
    private final BoxRepository boxRepository;

    /** @return one expected box per item, in request order */
    @Transactional
    public CreateShipmentsResponse create(CreateShipmentsRequest request) {
        Map<String, Destination> destinations = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (ShipmentCreate item : request.items()) {
            if (!item.nominalCm().isPositive()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "상자 크기는 0보다 커야 합니다.",
                        Map.of("trackingNo", item.trackingNo()));
            }
            if (!seen.add(item.trackingNo()) || shipmentRepository.existsById(item.trackingNo())) {
                throw new ApiException(HttpStatus.CONFLICT, "DUPLICATE_TRACKING_NO", "이미 있는 운송장번호입니다.",
                        Map.of("trackingNo", item.trackingNo()));
            }
            destinations.computeIfAbsent(item.destinationCode(), this::destinationByCode);
        }
        List<CreatedBox> boxes = new ArrayList<>();
        for (ShipmentCreate item : request.items()) {
            Shipment shipment = shipmentRepository.save(new Shipment(item.trackingNo(),
                    destinations.get(item.destinationCode()), item.nominalCm().scaledFor(item.trackingNo()).toEntity(),
                    item.weightKg(), item.handling(), item.contents()));
            Box box = boxRepository.save(Box.expected(shipment));
            boxes.add(new CreatedBox(box.getId(), item.trackingNo(), box.getDestination().getId(),
                    item.destinationCode()));
        }
        return new CreateShipmentsResponse(boxes.size(), boxes);
    }

    @Transactional(readOnly = true)
    public PageResponse<ShipmentView> list(String destinationCode, int page, int size) {
        var result = shipmentRepository.search(destinationCode, PageRequest.of(page - 1, size));
        return new PageResponse<>(result.map(ShipmentView::of).getContent(), result.getTotalElements());
    }

    @Transactional(readOnly = true)
    public ShipmentView get(String trackingNo) {
        return shipmentRepository.findById(trackingNo).map(ShipmentView::of)
                .orElseThrow(() -> ApiException.notFound("SHIPMENT_NOT_FOUND", "QR 정보를 찾을 수 없습니다.",
                        Map.of("trackingNo", trackingNo)));
    }

    /** Shared with box measurement: unknown codes are 404 UNKNOWN_DESTINATION_CODE. */
    public Destination destinationByCode(String code) {
        return destinationRepository.findByCode(code)
                .orElseThrow(() -> ApiException.notFound("UNKNOWN_DESTINATION_CODE", "없는 도착지 코드입니다.",
                        Map.of("destinationCode", code)));
    }
}
