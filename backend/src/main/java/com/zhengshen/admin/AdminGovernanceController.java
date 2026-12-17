package com.zhengshen.admin;

import com.zhengshen.admin.dto.AdminDtos.ActionResult;
import com.zhengshen.admin.dto.AdminDtos.AdminCreateUserRequest;
import com.zhengshen.admin.dto.AdminDtos.AdminUpdateRuleRequest;
import com.zhengshen.admin.dto.AdminDtos.AdminUpdateUserRequest;
import com.zhengshen.admin.dto.AdminDtos.AdminUpdateUserStatusRequest;
import com.zhengshen.admin.dto.AdminDtos.AdminUserItem;
import com.zhengshen.admin.dto.AdminDtos.NormClauseUpsertRequest;
import com.zhengshen.admin.dto.AdminDtos.NormKnowledgeClauseItem;
import com.zhengshen.admin.dto.AdminDtos.RuleConfigItem;
import com.zhengshen.admin.dto.AdminDtos.ScoringWeightsPayload;
import com.zhengshen.admin.dto.AdminDtos.ScoringWeightsUpdateRequest;
import com.zhengshen.common.api.ApiResponse;
import com.zhengshen.common.api.PageResult;
import com.zhengshen.common.enums.UserRole;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminGovernanceController {

    private final AdminGovernanceService adminGovernanceService;

    public AdminGovernanceController(AdminGovernanceService adminGovernanceService) {
        this.adminGovernanceService = adminGovernanceService;
    }

    @GetMapping("/users")
    public ApiResponse<PageResult<AdminUserItem>> listUsers(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) UserRole role,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword
    ) {
        return ApiResponse.ok(adminGovernanceService.listUsers(page, size, role, status, keyword));
    }

    @PostMapping("/users")
    public ApiResponse<AdminUserItem> createUser(@Valid @RequestBody AdminCreateUserRequest request) {
        return ApiResponse.ok(adminGovernanceService.createUser(request));
    }

    @PutMapping("/users/{id}")
    public ApiResponse<AdminUserItem> updateUser(
            @PathVariable Long id,
            @Valid @RequestBody AdminUpdateUserRequest request
    ) {
        return ApiResponse.ok(adminGovernanceService.updateUser(id, request));
    }

    @PatchMapping("/users/{id}/status")
    public ApiResponse<AdminUserItem> updateUserStatus(
            @PathVariable Long id,
            @Valid @RequestBody AdminUpdateUserStatusRequest request
    ) {
        return ApiResponse.ok(adminGovernanceService.updateUserStatus(id, request));
    }

    @GetMapping("/rules")
    public ApiResponse<List<RuleConfigItem>> listRules() {
        return ApiResponse.ok(adminGovernanceService.listRules());
    }

    @PutMapping("/rules/{ruleCode}")
    public ApiResponse<RuleConfigItem> updateRule(
            @PathVariable String ruleCode,
            @Valid @RequestBody AdminUpdateRuleRequest request
    ) {
        return ApiResponse.ok(adminGovernanceService.updateRule(ruleCode, request));
    }

    @GetMapping("/weights")
    public ApiResponse<ScoringWeightsPayload> getWeights() {
        return ApiResponse.ok(adminGovernanceService.getWeights());
    }

    @PutMapping("/weights")
    public ApiResponse<ScoringWeightsPayload> updateWeights(@Valid @RequestBody ScoringWeightsUpdateRequest request) {
        return ApiResponse.ok(adminGovernanceService.updateWeights(request));
    }

    @GetMapping("/clauses")
    public ApiResponse<PageResult<NormKnowledgeClauseItem>> listClauses(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String defectCodeRef,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) String keyword
    ) {
        return ApiResponse.ok(adminGovernanceService.listClauses(page, size, defectCodeRef, enabled, keyword));
    }

    @PostMapping("/clauses")
    public ApiResponse<NormKnowledgeClauseItem> createClause(@Valid @RequestBody NormClauseUpsertRequest request) {
        return ApiResponse.ok(adminGovernanceService.createClause(request));
    }

    @PutMapping("/clauses/{id}")
    public ApiResponse<NormKnowledgeClauseItem> updateClause(
            @PathVariable Long id,
            @Valid @RequestBody NormClauseUpsertRequest request
    ) {
        return ApiResponse.ok(adminGovernanceService.updateClause(id, request));
    }

    @DeleteMapping("/clauses/{id}")
    public ApiResponse<ActionResult> deleteClause(@PathVariable Long id) {
        return ApiResponse.ok(adminGovernanceService.deleteClause(id));
    }
}
