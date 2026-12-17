package com.zhengshen.orchestrator;

import com.zhengshen.common.event.EvidencePackageUploadedEvent;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class PreauditEventListener {

    private final PreauditOrchestratorService orchestratorService;

    public PreauditEventListener(PreauditOrchestratorService orchestratorService) {
        this.orchestratorService = orchestratorService;
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onEvidencePackageUploaded(EvidencePackageUploadedEvent event) {
        if (event == null || event.packageId() == null) {
            return;
        }
        orchestratorService.processUploadedPackage(event.packageId(), event.traceId());
    }
}
