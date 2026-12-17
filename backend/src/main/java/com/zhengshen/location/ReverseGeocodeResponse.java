package com.zhengshen.location;

public record ReverseGeocodeResponse(
        String locationText,
        String districtCode,
        String districtName,
        String city,
        String province,
        String source
) {
}
