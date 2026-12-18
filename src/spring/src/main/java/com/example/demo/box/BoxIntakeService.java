package com.example.demo.box;

import com.example.demo.stream.WebNotifier;
import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Destination;
import com.example.demo.execution.LoadingDispatcher;
import com.example.demo.repository.BoxRepository;
import com.example.demo.unreal.UnrealNotifier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Where a measured box enters the line. Loading is planned beforehand by a simulation (DT-34). */
@Service
@RequiredArgsConstructor
public class BoxIntakeService {

    private final BoxRepository boxRepository;
    private final UnrealNotifier unrealNotifier;
    private final LoadingDispatcher loadingDispatcher;
    private final WebNotifier webNotifier;

    @Transactional
    public void receive(Box box) {
        boxRepository.save(box);
        unrealNotifier.boxSpawned(box);
        loadingDispatcher.boxUpdated(box);
        webNotifier.boxUpdated(box, box.getDestination() == null ? 0 : bufferCount(box.getDestination()));
    }

    @Transactional(readOnly = true)
    public long bufferCount(Destination destination) {
        return boxRepository.countByDestinationIdAndStatus(destination.getId(), BoxStatus.BUFFERED);
    }
}
