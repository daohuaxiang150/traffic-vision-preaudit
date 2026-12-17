package com.zhengshen.location;

import com.zhengshen.common.api.ApiResponse;
import com.zhengshen.location.LocationDtos.AdminRegionLookupResponse;
import com.zhengshen.location.LocationDtos.AdminRegionNode;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;

@RestController
@RequestMapping("/api/v1/location/regions")
public class AdminRegionController {

    private static final CacheControl TREE_CACHE_CONTROL = CacheControl.maxAge(Duration.ofHours(24)).cachePrivate();

    private final AdminRegionCatalogService regionCatalogService;

    public AdminRegionController(AdminRegionCatalogService regionCatalogService) {
        this.regionCatalogService = regionCatalogService;
    }

    @GetMapping("/tree")
    public ResponseEntity<ApiResponse<List<AdminRegionNode>>> getTree() {
        return ResponseEntity.ok()
                .cacheControl(TREE_CACHE_CONTROL)
                .body(ApiResponse.ok(regionCatalogService.getTree()));
    }

    @GetMapping("/lookup")
    public ApiResponse<AdminRegionLookupResponse> lookup(@RequestParam String code) {
        return ApiResponse.ok(regionCatalogService.requireByCode(code));
    }
}
