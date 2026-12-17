package com.zhengshen.orchestrator;

import com.zhengshen.common.api.ApiResponse;
import com.zhengshen.orchestrator.PreauditOrchestratorService.PreparedRerun;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.OrchestratorHealthResponse;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.OrchestratorRerunResponse;
import org.slf4j.MDC;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/internal/orchestrator")
@PreAuthorize("hasRole('ADMIN')")
public class OrchestratorController {

    private final PreauditOrchestratorService orchestratorService;
    private final PreauditAsyncRunner preauditAsyncRunner;

    public OrchestratorController(
            PreauditOrchestratorService orchestratorService,
            PreauditAsyncRunner preauditAsyncRunner
    ) {
        this.orchestratorService = orchestratorService;
        this.preauditAsyncRunner = preauditAsyncRunner;
    }

    @GetMapping("/health")
    public ApiResponse<OrchestratorHealthResponse> getHealth() {
        return ApiResponse.ok(orchestratorService.getHealth());
    }

    @PostMapping("/packages/{packageId}/rerun")
    public ApiResponse<OrchestratorRerunResponse> rerunPackage(@PathVariable Long packageId) {
        PreparedRerun prepared = orchestratorService.prepareRerun(packageId);
        String traceId = MDC.get("traceId");
        boolean dispatched = false;
        try {
            preauditAsyncRunner.dispatchWithAcquiredLock(packageId, prepared.lockHandle(), traceId);
            dispatched = true;
            return ApiResponse.ok(prepared.response());
        } finally {
            if (!dispatched) {
                orchestratorService.releaseLockSafely(prepared.lockHandle());
            }
        }
    }
}
