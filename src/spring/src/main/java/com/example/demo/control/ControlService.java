package com.example.demo.control;

import com.example.demo.common.ApiException;
import com.example.demo.domain.Box;
import com.example.demo.domain.BoxStatus;
import com.example.demo.domain.Execution;
import com.example.demo.domain.ExecutionStatus;
import com.example.demo.domain.LoadJob;
import com.example.demo.domain.LoadJobStatus;
import com.example.demo.repository.BoxRepository;
import com.example.demo.repository.ExecutionRepository;
import com.example.demo.repository.LoadJobRepository;
import com.example.demo.stream.WebNotifier;
import com.example.demo.unreal.UnrealGateway;
import com.example.demo.unreal.UnrealNotifier;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/**
 * 관제 화면 buttons for the Unreal simulation (DT-39): reset, pause, resume, speed.
 * shortcut: pause and speed are kept in memory only (back to running at 1x after a server restart).
 */
@Service
@RequiredArgsConstructor
public class ControlService {

    public enum Action { RESET, PAUSE, RESUME, SET_SPEED }

    public record ControlRequest(Action action, Double speed) {
    }

    public record ControlState(boolean paused, double speed, boolean unrealConnected) {
    }

    /** Unreal control message. @param speed only with SET_SPEED */
    public record Control(Action action, Double speed) {
    }

    private static final List<LoadJobStatus> UNFINISHED =
            List.of(LoadJobStatus.PLANNING, LoadJobStatus.PLANNED, LoadJobStatus.CONFIRMED, LoadJobStatus.EXECUTING);

    private final LoadJobRepository loadJobRepository;
    private final ExecutionRepository executionRepository;
    private final BoxRepository boxRepository;
    private final UnrealGateway gateway;
    private final UnrealNotifier unrealNotifier;
    private final WebNotifier webNotifier;

    private volatile boolean paused;
    private volatile double speed = 1.0;

    public ControlState state() {
        return new ControlState(paused, speed, gateway.connected());
    }

    @Transactional
    public ControlState apply(ControlRequest request) {
        if (request.action() == null) {
            throw invalid("action이 필요합니다.");
        }
        switch (request.action()) {
            case RESET -> {
                resetWork();
                paused = false;
                speed = 1.0;
            }
            case PAUSE -> paused = true;
            case RESUME -> paused = false;
            case SET_SPEED -> {
                if (request.speed() == null || request.speed() < 0.1 || request.speed() > 10) {
                    throw invalid("SET_SPEED에는 0.1~10 사이의 speed가 필요합니다.");
                }
                speed = request.speed();
            }
        }
        unrealNotifier.control(new Control(request.action(),
                request.action() == Action.SET_SPEED ? request.speed() : null));
        ControlState state = state();
        webNotifier.control(state);
        return state;
    }

    /**
     * RESET empties the Unreal scene, so loading cannot go on: unfinished load jobs are cancelled, pallets being
     * loaded end as FAILED, and boxes not on a pallet are freed for the next simulation. Records stay.
     */
    private void resetWork() {
        for (LoadJob found : loadJobRepository.findByStatusIn(UNFINISHED)) {
            LoadJob job = loadJobRepository.findWithLockById(found.getId()).orElseThrow();
            for (Execution e : executionRepository.findByLoadJobIdOrderByPalletSeqAsc(job.getId())) {
                if (e.getStatus() == ExecutionStatus.READY || e.getStatus() == ExecutionStatus.RUNNING) {
                    e.dispatched(null);
                    e.finish(ExecutionStatus.FAILED);
                }
            }
            for (Box box : boxRepository.findByLoadJobIdOrderByIdAsc(job.getId())) {
                if (box.getStatus() != BoxStatus.PLACED) {
                    box.release();
                }
            }
            job.changeStatus(LoadJobStatus.CANCELLED);
            webNotifier.loadJobCancelled(job);
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message, Map.of());
    }
}
