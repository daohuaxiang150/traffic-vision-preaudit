package com.zhengshen.orchestrator;

import com.zhengshen.orchestrator.PipelineLockManager.LockHandle;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

@Component
public class PreauditAsyncRunner {

    private final PreauditOrchestratorService orchestratorService;

    public PreauditAsyncRunner(PreauditOrchestratorService orchestratorService) {
        this.orchestratorService = orchestratorService;
    }

    @Async
    public void dispatchWithAcquiredLock(Long packageId, LockHandle handle, String traceId) {
        orchestratorService.executePipelineWithAcquiredLock(packageId, handle, traceId);
    }
}
