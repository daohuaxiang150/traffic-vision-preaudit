package com.zhengshen.review;

import com.zhengshen.common.api.ApiResponse;
import com.zhengshen.common.api.PageResult;
import com.zhengshen.common.enums.FinalDecision;
import com.zhengshen.common.enums.ReviewAction;
import com.zhengshen.common.util.ClientIpResolver;
import com.zhengshen.review.dto.ReviewDtos.OfficerPersonalStats;
import com.zhengshen.review.dto.ReviewDtos.OfficerReviewDetail;
import com.zhengshen.review.dto.ReviewDtos.ReviewSignoffLogItem;
import com.zhengshen.review.dto.ReviewDtos.SignoffRequest;
import com.zhengshen.review.dto.ReviewDtos.SignoffResponse;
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
@RequestMapping("/api/v1/officer/reviews")
public class OfficerReviewController {

    private final OfficerReviewService officerReviewService;

    public OfficerReviewController(OfficerReviewService officerReviewService) {
        this.officerReviewService = officerReviewService;
    }

    @GetMapping("/logs")
    @PreAuthorize("hasAnyRole('OFFICER', 'ADMIN')")
    public ApiResponse<PageResult<ReviewSignoffLogItem>> listSignoffLogs(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Long packageId,
            @RequestParam(required = false) Long officerId,
            @RequestParam(required = false) ReviewAction action,
            @RequestParam(required = false) FinalDecision decision
    ) {
        return ApiResponse.ok(officerReviewService.listSignoffLogs(
                page,
                size,
                packageId,
                officerId,
                action,
                decision
        ));
    }

    @GetMapping("/my-stats")
    @PreAuthorize("hasAnyRole('OFFICER', 'ADMIN')")
    public ApiResponse<OfficerPersonalStats> getMyStats(
            @RequestParam(defaultValue = "30") int days,
            @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return ApiResponse.ok(officerReviewService.getMyReviewStats(days, currentUser));
    }

    @GetMapping("/{packageId}")
    @PreAuthorize("hasAnyRole('OFFICER', 'ADMIN')")
    public ApiResponse<OfficerReviewDetail> getReviewDetail(
            @PathVariable Long packageId,
            @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return ApiResponse.ok(officerReviewService.getReviewDetail(packageId, currentUser));
    }

    @PostMapping("/{packageId}/signoff")
    @PreAuthorize("hasRole('OFFICER')")
    public ApiResponse<SignoffResponse> signoffPackage(
            @PathVariable Long packageId,
            @Valid @RequestBody SignoffRequest request,
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(officerReviewService.signoffPackage(
                packageId,
                request,
                currentUser,
                ClientIpResolver.resolve(httpRequest)
        ));
    }
}
