package com.example.demo.destination;

import com.example.demo.common.ApiException;
import com.example.demo.destination.DestinationDtos.DestinationCreate;
import com.example.demo.destination.DestinationDtos.DestinationList;
import com.example.demo.destination.DestinationDtos.DestinationUpdate;
import com.example.demo.destination.DestinationDtos.DestinationView;
import com.example.demo.destination.DestinationDtos.PalletTypeList;
import com.example.demo.destination.DestinationDtos.PalletTypeView;
import com.example.demo.domain.Destination;
import com.example.demo.domain.PalletType;
import com.example.demo.repository.DestinationRepository;
import com.example.demo.repository.PalletTypeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/** Reference data managed from the web: destinations and pallet types. */
@Service
@RequiredArgsConstructor
public class DestinationService {

    private static final int DEFAULT_BUFFER_CAPACITY = 10;

    private final DestinationRepository destinationRepository;
    private final PalletTypeRepository palletTypeRepository;

    @Transactional(readOnly = true)
    public DestinationList list() {
        var items = destinationRepository.findAll(Sort.by("id")).stream().map(DestinationView::of).toList();
        return new DestinationList(items, items.size());
    }

    @Transactional
    public DestinationView create(DestinationCreate request) {
        if (destinationRepository.findByCode(request.code()).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "DUPLICATE_CODE", "이미 있는 행선지 코드입니다.",
                    Map.of("code", request.code()));
        }
        int capacity = request.bufferCapacity() == null ? DEFAULT_BUFFER_CAPACITY : request.bufferCapacity();
        Destination destination = destinationRepository.save(
                new Destination(request.code(), request.name(), capacity, palletType(request.palletTypeId())));
        return DestinationView.of(destination);
    }

    @Transactional
    public DestinationView update(long destinationId, DestinationUpdate request) {
        Destination destination = destinationRepository.findById(destinationId)
                .orElseThrow(() -> ApiException.notFound("DESTINATION_NOT_FOUND", "도착지를 찾을 수 없습니다.",
                        Map.of("destinationId", destinationId)));
        PalletType palletType = request.palletTypeId() == null ? null : palletType(request.palletTypeId());
        destination.update(request.name(), request.bufferCapacity(), palletType, request.active());
        return DestinationView.of(destination);
    }

    @Transactional(readOnly = true)
    public PalletTypeList palletTypes() {
        return new PalletTypeList(palletTypeRepository.findAll(Sort.by("id")).stream().map(PalletTypeView::of).toList());
    }

    private PalletType palletType(long palletTypeId) {
        return palletTypeRepository.findById(palletTypeId)
                .orElseThrow(() -> ApiException.notFound("PALLET_TYPE_NOT_FOUND", "팔레트 규격을 찾을 수 없습니다.",
                        Map.of("palletTypeId", palletTypeId)));
    }
}
