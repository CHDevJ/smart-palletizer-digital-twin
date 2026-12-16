package com.example.demo.dev;

import com.example.demo.box.BoxIntakeService;
import com.example.demo.common.ApiDtos.SizeCmDto;
import com.example.demo.common.ApiException;
import com.example.demo.domain.Box;
import com.example.demo.domain.Destination;
import com.example.demo.domain.Handling;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.MeasurementStatus;
import com.example.demo.domain.Shipment;
import com.example.demo.domain.SizeCm;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.ShipmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Creates virtual boxes (QR info + measurement) and feeds them through the same intake as real boxes.
 * Rules from the 12-16 meeting agenda: fixed seed for reproducibility, small measurement noise,
 * some boxes whose real size differs a lot from the declared size.
 */
@Service
@RequiredArgsConstructor
public class VirtualBoxGenerator {

    /** Declared sizes (w, d, h cm). Korea Post box sizes 1~6, until the team fixes the 5 box types. */
    static final double[][] CATALOG = {
            {22, 19, 9}, {27, 18, 15}, {34, 25, 21}, {41, 31, 28}, {48, 38, 34}, {52, 48, 40},
    };
    /** Measurement noise, ±cm (to be replaced by the vision team's measured error). */
    static final double NOISE_CM = 0.3;
    static final double FRAGILE_RATE = 0.1;

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final DestinationRepository destinationRepository;
    private final ShipmentRepository shipmentRepository;
    private final BoxIntakeService boxIntakeService;

    public record Request(String destinationCode, int count, Long seed, double mismatchRate) {
    }

    public record CreatedBox(Long boxId, String trackingNo, SizeCmDto nominalCm, SizeCmDto measuredCm,
                             BigDecimal weightKg, Set<Handling> handling, boolean sizeMismatch) {
    }

    public record Result(long seed, String destinationCode, List<CreatedBox> boxes, List<Long> loadJobIds,
                         long bufferCount) {
    }

    @Transactional
    public Result generate(Request request) {
        Destination destination = destinationRepository.findByCode(request.destinationCode())
                .orElseThrow(() -> ApiException.notFound("DESTINATION_NOT_FOUND", "도착지를 찾을 수 없습니다.",
                        Map.of("destinationCode", request.destinationCode())));
        long seed = request.seed() != null ? request.seed() : new Random().nextLong();
        Random random = new Random(seed);

        String prefix = LocalDate.now().format(DAY);
        int nextSeq = nextSequence(prefix);

        List<CreatedBox> created = new ArrayList<>();
        List<Long> loadJobIds = new ArrayList<>();
        for (int i = 0; i < request.count(); i++) {
            double[] declared = CATALOG[random.nextInt(CATALOG.length)];
            boolean mismatch = random.nextDouble() < request.mismatchRate();
            double[] measured = measure(declared, mismatch, random);
            BigDecimal weight = cm(declared[0] * declared[1] * declared[2] / 1000.0 * (0.1 + 0.2 * random.nextDouble()));
            Set<Handling> handling = random.nextDouble() < FRAGILE_RATE ? Set.of(Handling.FRAGILE) : Set.of();

            String trackingNo = prefix + String.format("%04d", nextSeq++);
            SizeCm nominal = size(declared);
            Shipment shipment = shipmentRepository.save(
                    new Shipment(trackingNo, destination, nominal, weight, handling, "가상 박스"));
            Box box = new Box(shipment, destination, MeasurementStatus.OK, null,
                    size(declared), size(measured), OffsetDateTime.now());
            boxIntakeService.receive(box).map(LoadJob::getId).ifPresent(loadJobIds::add);

            created.add(new CreatedBox(box.getId(), trackingNo, SizeCmDto.of(nominal), SizeCmDto.of(box.getMeasured()),
                    weight, handling, mismatch));
        }
        return new Result(seed, destination.getCode(), created, loadJobIds,
                boxIntakeService.bufferCount(destination));
    }

    private int nextSequence(String prefix) {
        String max = shipmentRepository.findMaxTrackingNoWithPrefix(prefix);
        int next = max == null ? 1 : Integer.parseInt(max.substring(prefix.length())) + 1;
        return next;
    }

    /** Small noise on every side; a mismatched box is 3~6cm off on one side. */
    private static double[] measure(double[] declared, boolean mismatch, Random random) {
        double[] m = new double[3];
        for (int k = 0; k < 3; k++) {
            m[k] = declared[k] + (random.nextDouble() * 2 - 1) * NOISE_CM;
        }
        if (mismatch) {
            int side = random.nextInt(3);
            double delta = 3 + random.nextDouble() * 3;
            m[side] += random.nextBoolean() ? delta : -Math.min(delta, declared[side] / 2);
        }
        if (m[0] < m[1]) {
            double t = m[0];
            m[0] = m[1];
            m[1] = t;
        }
        return m;
    }

    private static SizeCm size(double[] v) {
        return new SizeCm(cm(v[0]), cm(v[1]), cm(v[2]));
    }

    private static BigDecimal cm(double v) {
        return BigDecimal.valueOf(v).setScale(1, RoundingMode.HALF_UP);
    }
}
