package com.zhengshen.queue;

import com.zhengshen.common.api.ApiResponse;
import com.zhengshen.common.api.PageResult;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.util.ClientIpResolver;
import com.zhengshen.queue.dto.QueueDtos.QueueClaimResponse;
import com.zhengshen.queue.dto.QueueDtos.QueuePackageItem;
import com.zhengshen.queue.dto.QueueDtos.QueueReleaseRequest;
import com.zhengshen.queue.dto.QueueDtos.QueueReleaseResponse;
import com.zhengshen.security.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/officer/queue")
public class OfficerQueueController {

    private final PriorityQueueService priorityQueueService;

    public OfficerQueueController(PriorityQueueService priorityQueueService) {
        this.priorityQueueService = priorityQueueService;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('OFFICER', 'ADMIN')")
    public ApiResponse<PageResult<QueuePackageItem>> listQueue(
            @RequestParam(required = false) QueueTier tier,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String districtCode,
            @RequestParam(required = false) String plate,
            @RequestParam(defaultValue = "false") boolean onlyMine,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return ApiResponse.ok(priorityQueueService.listQueue(
                tier,
                status,
                districtCode,
                plate,
                onlyMine,
                page,
                size,
                currentUser
        ));
    }

    @PostMapping("/{packageId}/claim")
    @PreAuthorize("hasRole('OFFICER')")
    public ApiResponse<QueueClaimResponse> claimPackage(
            @PathVariable Long packageId,
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            HttpServletRequest request
    ) {
        return ApiResponse.ok(priorityQueueService.claimPackage(
                packageId,
                currentUser,
                ClientIpResolver.resolve(request)
        ));
    }

    @PostMapping("/{packageId}/release")
    @PreAuthorize("hasAnyRole('OFFICER', 'ADMIN')")
    public ApiResponse<QueueReleaseResponse> releasePackage(
            @PathVariable Long packageId,
            @Valid @RequestBody(required = false) QueueReleaseRequest body,
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            HttpServletRequest request
    ) {
        String reason = body != null ? body.reason() : null;
        return ApiResponse.ok(priorityQueueService.releasePackage(
                packageId,
                reason,
                currentUser,
                ClientIpResolver.resolve(request)
        ));
    }
}
