package com.zhengshen.admin;

import com.zhengshen.admin.dto.AdminDtos.AnalyticsOverview;
import com.zhengshen.admin.dto.AdminDtos.DailyTrendItem;
import com.zhengshen.admin.dto.AdminDtos.DefectDistributionItem;
import com.zhengshen.admin.dto.AdminDtos.DistrictHeatmapItem;
import com.zhengshen.common.api.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/analytics")
@PreAuthorize("hasAnyRole('ADMIN', 'OFFICER')")
public class AdminAnalyticsController {

    private final AdminAnalyticsService adminAnalyticsService;

    public AdminAnalyticsController(AdminAnalyticsService adminAnalyticsService) {
        this.adminAnalyticsService = adminAnalyticsService;
    }

    @GetMapping("/overview")
    public ApiResponse<AnalyticsOverview> getOverview(@RequestParam(defaultValue = "30") int days) {
        return ApiResponse.ok(adminAnalyticsService.getOverview(days));
    }

    @GetMapping("/defects")
    public ApiResponse<List<DefectDistributionItem>> getDefects(@RequestParam(defaultValue = "30") int days) {
        return ApiResponse.ok(adminAnalyticsService.getDefectDistribution(days));
    }

    @GetMapping("/heatmap")
    public ApiResponse<List<DistrictHeatmapItem>> getHeatmap(@RequestParam(defaultValue = "30") int days) {
        return ApiResponse.ok(adminAnalyticsService.getDistrictHeatmap(days));
    }

    @GetMapping("/trend")
    public ApiResponse<List<DailyTrendItem>> getTrend(@RequestParam(defaultValue = "14") int days) {
        return ApiResponse.ok(adminAnalyticsService.getDailyTrend(days));
    }
}
