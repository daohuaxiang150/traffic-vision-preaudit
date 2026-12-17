package com.zhengshen.location;

import com.zhengshen.common.api.ApiResponse;
import com.zhengshen.location.LocationDtos.LocationSearchResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/citizen/location")
public class LocationController {

    private final ReverseGeocoderService reverseGeocoderService;

    public LocationController(ReverseGeocoderService reverseGeocoderService) {
        this.reverseGeocoderService = reverseGeocoderService;
    }

    @GetMapping("/reverse")
    public ApiResponse<ReverseGeocodeResponse> reverse(
            @RequestParam double lng,
            @RequestParam double lat
    ) {
        return ApiResponse.ok(reverseGeocoderService.reverseGeocode(lng, lat));
    }

    @GetMapping("/search")
    public ApiResponse<LocationSearchResponse> search(
            @RequestParam String keyword,
            @RequestParam(required = false) String city,
            @RequestParam(defaultValue = "10") int limit
    ) {
        return ApiResponse.ok(reverseGeocoderService.searchLocations(keyword, city, limit));
    }
}
