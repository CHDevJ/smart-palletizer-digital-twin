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
import java.util.Optional;
import java.util.Set;

/** QR info registered ahead of measurement. All items of one request are saved or none. */
@Service
@RequiredArgsConstructor
public class ShipmentService {

    private final ShipmentRepository shipmentRepository;
    private final DestinationRepository destinationRepository;
    private final BoxRepository boxRepository;

    /**
     * Checks every item before saving anything, so one response lists all bad rows of an upload (DT-50).
     * The status and code are those of the first bad row; details.errors has them all.
     * @return one expected box per item, in request order
     */
    @Transactional
    public CreateShipmentsResponse create(CreateShipmentsRequest request) {
        Map<String, Optional<Destination>> destinations = new HashMap<>();
        Set<String> seen = new HashSet<>();
        List<RowError> errors = new ArrayList<>();
        for (int i = 0; i < request.items().size(); i++) {
            ShipmentCreate item = request.items().get(i);
            if (!item.nominalCm().isPositive()) {
                errors.add(new RowError(i, item, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "상자 크기는 0보다 커야 합니다."));
            }
            if (!seen.add(item.trackingNo()) || shipmentRepository.existsById(item.trackingNo())) {
                errors.add(new RowError(i, item, HttpStatus.CONFLICT, "DUPLICATE_TRACKING_NO", "이미 있는 운송장번호입니다."));
            }
            if (destinations.computeIfAbsent(item.destinationCode(), destinationRepository::findByCode).isEmpty()) {
                errors.add(new RowError(i, item, HttpStatus.NOT_FOUND, "UNKNOWN_DESTINATION_CODE", "없는 도착지 코드입니다."));
            }
        }
        if (!errors.isEmpty()) {
            RowError first = errors.get(0);
            Map<String, Object> details = new HashMap<>();
            details.put("trackingNo", first.item().trackingNo());
            details.put("destinationCode", first.item().destinationCode());
            details.put("errors", errors.stream().map(RowError::toMap).toList());
            String message = errors.size() == 1 ? first.message()
                    : first.message() + " (오류 " + errors.size() + "건)";
            throw new ApiException(first.status(), first.code(), message, details);
        }
        List<CreatedBox> boxes = new ArrayList<>();
        for (ShipmentCreate item : request.items()) {
            Shipment shipment = shipmentRepository.save(new Shipment(item.trackingNo(),
                    destinations.get(item.destinationCode()).orElseThrow(), item.nominalCm().scaledFor(item.trackingNo()).toEntity(),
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
    /** @param index 0-based row of the request items */
    private record RowError(int index, ShipmentCreate item, HttpStatus status, String code, String message) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new HashMap<>();
            m.put("index", index);
            m.put("trackingNo", item.trackingNo());
            m.put("destinationCode", item.destinationCode());
            m.put("code", code);
            m.put("message", message);
            return m;
        }
    }

    public Destination destinationByCode(String code) {
        return destinationRepository.findByCode(code)
                .orElseThrow(() -> ApiException.notFound("UNKNOWN_DESTINATION_CODE", "없는 도착지 코드입니다.",
                        Map.of("destinationCode", code)));
    }
}
