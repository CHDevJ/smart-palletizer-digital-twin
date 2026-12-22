package com.example.demo.execution;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Moves the pallet on after the request that changed a box has committed, on a background thread (DT-71):
 * a re-plan can take seconds and vision must not wait for it. Tests set loading.dispatch-async=false.
 */
@Slf4j
@Component
public class BoxUpdateListener {

    private final LoadingDispatcher dispatcher;
    private final TaskExecutor executor;
    private final boolean async;

    public BoxUpdateListener(LoadingDispatcher dispatcher, @Qualifier("applicationTaskExecutor") TaskExecutor executor,
                             @Value("${loading.dispatch-async:true}") boolean async) {
        this.dispatcher = dispatcher;
        this.executor = executor;
        this.async = async;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onBoxUpdated(BoxUpdatedEvent event) {
        Runnable moveOn = () -> {
            try {
                dispatcher.moveOn(event.loadJobId());
            } catch (RuntimeException e) {
                log.error("Moving load job {} on failed", event.loadJobId(), e);
            }
        };
        if (async) {
            executor.execute(moveOn);
        } else {
            moveOn.run();
        }
    }
}
