package com.example.demo.box;

import com.example.demo.stream.WebNotifier;
import com.example.demo.box.BoxDtos.BoxView;
import com.example.demo.box.BoxDtos.Buffer;
import com.example.demo.box.BoxDtos.MeasurementCreate;
import com.example.demo.box.BoxDtos.MeasurementResult;
import com.example.demo.common.ApiDtos.SizeCmDto;
import com.example.demo.common.ApiException;
import com.example.demo.common.PageResponse;
import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Destination;
import com.example.demo.domain.MeasurementStatus;
import com.example.demo.domain.RemeasureReason;
import com.example.demo.domain.PalletType;
import com.example.demo.domain.Shipment;
import com.example.demo.execution.LoadingDispatcher;
import com.example.demo.repository.BoxRepository;
import com.example.demo.repository.ShipmentRepository;
import com.example.demo.shipment.ShipmentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** POST /boxes/measurements from vision, and box queries. */
@Slf4j
@Service
@RequiredArgsConstructor
public class BoxService {

    private final BoxRepository boxRepository;
    private final ShipmentRepository shipmentRepository;
    private final ShipmentService shipmentService;
    private final BoxIntakeService boxIntakeService;
    private final LoadingDispatcher loadingDispatcher;
    private final WebNotifier webNotifier;

    /** @param created false when the tracking number was already measured OK (replayed request). */
    public record Measured(MeasurementResult result, boolean created) {
    }

    @Transactional
    public Measured measure(MeasurementCreate req) {
        if (req.status() == MeasurementStatus.REJECT && req.trackingNo() == null) {
            return rejectUnreadable(req);
        }
        if (req.status() == MeasurementStatus.REJECT
                && req.reason() != RemeasureReason.MEASURE_FAILED && req.reason() != RemeasureReason.SIZE_MISMATCH) {
            throw invalid("QR을 읽은 상자의 REJECT 사유는 MEASURE_FAILED나 SIZE_MISMATCH입니다.");
        }
        if (req.status() == MeasurementStatus.OK && (req.measuredCm() == null || req.trackingNo() == null)) {
            throw invalid("OK 판정이면 trackingNo와 measuredCm이 필요합니다.");
        }
        if (req.destinationCode() == null || req.destinationCode().isBlank() || req.nominalCm() == null) {
            throw invalid("QR을 읽은 상자는 destinationCode와 nominalCm이 필요합니다.");
        }
        if (req.reason() == RemeasureReason.QR_UNREADABLE) {
            throw invalid("QR을 못 읽은 상자는 REJECT로 보냅니다.");
        }
        Destination destination = shipmentService.destinationByCode(req.destinationCode());
        SizeCmDto nominal = req.nominalCm().scaledFor(req.trackingNo());
        SizeCmDto measured = req.measuredCm() == null ? null : req.measuredCm().scaledFor(req.trackingNo());

        Optional<Box> previous = Optional.empty();
        Shipment shipment = null;
        if (req.trackingNo() != null) {
            previous = boxRepository.findFirstByShipmentTrackingNoOrderByIdDesc(req.trackingNo());
            if (previous.isPresent() && previous.get().getStatus() != BoxStatus.EXPECTED
                    && previous.get().getStatus() != BoxStatus.REMEASURE_WAITING) {
                return new Measured(result(previous.get()), false);
            }
            shipment = shipmentRepository.findById(req.trackingNo()).orElse(null);
            if (shipment == null) {
                // Box.shipment is the only place the tracking number is stored, so keep a minimal QR record.
                log.warn("No QR info for tracking number {}, registering it from the measurement", req.trackingNo());
                shipment = shipmentRepository.save(new Shipment(req.trackingNo(), destination,
                        nominal.toEntity(), null, null, null));
            } else if (!shipment.getDestination().getId().equals(destination.getId())) {
                log.warn("Tracking number {}: vision sent destination {} but QR info says {}, using QR info",
                        req.trackingNo(), req.destinationCode(), shipment.getDestination().getCode());
                destination = shipment.getDestination();
            }
        }
        checkDimensions(destination.getPalletType(), nominal, measured);

        Box box;
        if (previous.isPresent()) {
            box = previous.get();
            box.remeasure(destination, req.status(), req.reason(), nominal.toEntity(),
                    measured == null ? null : measured.toEntity(), req.measuredAt());
        } else {
            box = new Box(shipment, destination, req.status(), req.reason(), nominal.toEntity(),
                    measured == null ? null : measured.toEntity(), req.measuredAt());
        }
        boxIntakeService.receive(box);
        return new Measured(result(box), true);
    }

    /** QR unreadable: nothing links this box to a shipment or destination, so it is kept as its own record. */
    private Measured rejectUnreadable(MeasurementCreate req) {
        if (req.reason() != null && req.reason() != RemeasureReason.QR_UNREADABLE) {
            throw invalid("trackingNo가 없는 REJECT의 사유는 QR_UNREADABLE만 됩니다.");
        }
        if (req.measuredCm() != null && !req.measuredCm().isPositive()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DIMENSIONS", "상자 크기가 0 이하입니다.",
                    Map.of("sizeCm", req.measuredCm()));
        }
        Box box = new Box(null, null, MeasurementStatus.REJECT, RemeasureReason.QR_UNREADABLE, null,
                req.measuredCm() == null ? null : req.measuredCm().toEntity(), req.measuredAt());
        boxIntakeService.receive(box);
        return new Measured(new MeasurementResult(box.getId(), null, box.getStatus(), null, null, null), true);
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message, null);
    }

    private static void checkDimensions(PalletType pallet, SizeCmDto... sizes) {
        for (SizeCmDto size : sizes) {
            if (size == null) continue;
            if (!size.isPositive() || !fitsPallet(size, pallet)) {
                Map<String, Object> details = new HashMap<>();
                details.put("sizeCm", size);
                details.put("palletTypeId", pallet.getId());
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DIMENSIONS",
                        "상자 크기가 0 이하이거나 팔레트보다 큽니다.", details);
            }
        }
    }

    /** Horizontal rotation allowed, so compare long side with long side. */
    static boolean fitsPallet(SizeCmDto size, PalletType pallet) {
        BigDecimal boxLong = size.w().max(size.d());
        BigDecimal boxShort = size.w().min(size.d());
        BigDecimal palletLong = pallet.getLengthCm().max(pallet.getWidthCm());
        BigDecimal palletShort = pallet.getLengthCm().min(pallet.getWidthCm());
        BigDecimal maxHeight = pallet.getMaxStackHeightCm();
        return boxLong.compareTo(palletLong) <= 0 && boxShort.compareTo(palletShort) <= 0
                && (maxHeight == null || size.h().compareTo(maxHeight) <= 0);
    }

    private MeasurementResult result(Box box) {
        Destination destination = box.getDestination();
        return new MeasurementResult(box.getId(), box.getTrackingNo(), box.getStatus(), destination.getId(),
                new Buffer(boxIntakeService.bufferCount(destination), destination.getBufferCapacity()),
                box.getLoadJob() == null ? null : box.getLoadJob().getId());
    }

    /**
     * 관제 담당자: a QR-unreadable reject has no tracking number, so the operator picks which planned box it was.
     * That box becomes REJECTED and its spot is handled like any other reject (re-plan, then finish the pallet).
     */
    @Transactional
    public BoxView exclude(long boxId, long rejectBoxId) {
        Box box = boxRepository.findById(boxId)
                .orElseThrow(() -> ApiException.notFound("BOX_NOT_FOUND", "상자를 찾을 수 없습니다.", Map.of("boxId", boxId)));
        if (box.getStatus() != BoxStatus.EXPECTED) {
            throw new ApiException(HttpStatus.CONFLICT, "BOX_NOT_EXPECTED", "아직 들어오지 않은 상자만 배제할 수 있습니다.",
                    Map.of("boxId", boxId, "status", box.getStatus().name()));
        }
        Box reject = boxRepository.findById(rejectBoxId)
                .orElseThrow(() -> ApiException.notFound("BOX_NOT_FOUND", "상자를 찾을 수 없습니다.",
                        Map.of("boxId", rejectBoxId)));
        if (!reject.isUnmatchedUnreadableReject()) {
            throw new ApiException(HttpStatus.CONFLICT, "REJECT_NOT_MATCHABLE",
                    "QR을 못 읽은 불량 중 아직 배제와 연결되지 않은 상자만 고를 수 있습니다.",
                    Map.of("rejectBoxId", rejectBoxId));
        }
        reject.matchTo(box);
        box.excludeAsUnreadable();
        loadingDispatcher.boxUpdated(box);
        webNotifier.boxUpdated(box, boxIntakeService.bufferCount(box.getDestination()));
        return BoxView.of(box);
    }

    @Transactional(readOnly = true)
    public PageResponse<BoxView> list(BoxStatus status, Long destinationId, int page, int size) {
        var result = boxRepository.search(status, destinationId, PageRequest.of(page - 1, size));
        return new PageResponse<>(result.map(BoxView::of).getContent(), result.getTotalElements());
    }

    @Transactional(readOnly = true)
    public BoxView get(long boxId) {
        return boxRepository.findById(boxId).map(BoxView::of)
                .orElseThrow(() -> ApiException.notFound("BOX_NOT_FOUND", "상자를 찾을 수 없습니다.",
                        Map.of("boxId", boxId)));
    }
}
