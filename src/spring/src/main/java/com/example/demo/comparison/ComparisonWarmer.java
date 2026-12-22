package com.example.demo.comparison;

import com.example.demo.repository.ExecutionRepository;
import com.example.demo.stream.WebNotifier.PalletCompleted;
import com.example.demo.stream.WebNotifier.WebEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * When the last pallet of a load job is done, computes its comparison in the background so the result screen
 * gets it at once (DT-72). Tests turn it off with comparison.precompute=false.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "comparison.precompute", havingValue = "true", matchIfMissing = true)
class ComparisonWarmer {

    private final ComparisonService comparisonService;
    private final ExecutionRepository executionRepository;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onWebEvent(WebEvent event) {
        if (!(event.data() instanceof PalletCompleted p) || p.nextPalletId() != null) {
            return;
        }
        executionRepository.findLoadJobIdById(p.executionId()).ifPresent(loadJobId -> {
            try {
                comparisonService.compare(loadJobId);
            } catch (RuntimeException e) {
                log.warn("Comparison of load job {} not computed ahead: {}", loadJobId, e.getMessage());
            }
        });
    }
}
