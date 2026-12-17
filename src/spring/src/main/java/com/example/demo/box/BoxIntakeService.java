package com.example.demo.box;

import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Destination;
import com.example.demo.domain.LoadJob;
import com.example.demo.loadjob.LoadJobService;
import com.example.demo.repository.BoxRepository;
import com.example.demo.unreal.UnrealNotifier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * Entry point for measured boxes (virtual boxes now, vision later).
 * OK boxes go into the destination buffer; when it reaches capacity a load job is created
 * from the oldest boxes and planning starts.
 */
@Service
@RequiredArgsConstructor
public class BoxIntakeService {

    private final BoxRepository boxRepository;
    private final LoadJobService loadJobService;
    private final UnrealNotifier unrealNotifier;

    /** @return the load job created because this box filled the buffer, if any */
    @Transactional
    public Optional<LoadJob> receive(Box box) {
        boxRepository.save(box);
        unrealNotifier.boxSpawned(box);
        if (box.getStatus() != BoxStatus.BUFFERED) {
            return Optional.empty();
        }
        Destination destination = box.getDestination();
        List<Box> buffered = boxRepository.findByDestinationIdAndStatusOrderByMeasuredAtAscIdAsc(
                destination.getId(), BoxStatus.BUFFERED);
        int capacity = destination.getBufferCapacity();
        if (buffered.size() < capacity) {
            return Optional.empty();
        }
        return Optional.of(loadJobService.createAuto(destination, buffered.subList(0, capacity)));
    }

    @Transactional(readOnly = true)
    public long bufferCount(Destination destination) {
        return boxRepository.countByDestinationIdAndStatus(destination.getId(), BoxStatus.BUFFERED);
    }
}
