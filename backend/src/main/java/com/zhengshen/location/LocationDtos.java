package com.zhengshen.location;

import java.util.List;

public final class LocationDtos {

    private LocationDtos() {
    }

    public record LocationSearchItem(
            String name,
            String address,
            String districtCode,
            String districtName,
            String city,
            String province,
            double lng,
            double lat
    ) {
    }

    public record LocationSearchResponse(
            List<LocationSearchItem> items,
            String source
    ) {
    }

    public record AdminRegionNode(
            String code,
            String name,
            int level,
            double centerLng,
            double centerLat,
            List<AdminRegionNode> children
    ) {
    }

    public record AdminRegionLookupResponse(
            String code,
            String name,
            String parentCode,
            int level,
            String fullName,
            String province,
            String city,
            String district,
            List<String> pathCodes,
            List<String> pathNames,
            double centerLng,
            double centerLat
    ) {
    }
}
