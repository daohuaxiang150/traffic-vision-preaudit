package com.zhengshen.location;

import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.config.ZhengshenProperties;
import com.zhengshen.location.LocationDtos.AdminRegionLookupResponse;
import com.zhengshen.location.LocationDtos.LocationSearchItem;
import com.zhengshen.location.LocationDtos.LocationSearchResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

@Service
public class ReverseGeocoderService {

    private static final Logger log = LoggerFactory.getLogger(ReverseGeocoderService.class);
    private static final Pattern KEY_QUERY_PATTERN = Pattern.compile("(?i)([?&]key=)[^&\\s\"']+");
    private static final int MAX_KEYWORD_LENGTH = 80;
    private static final int MAX_CITY_LENGTH = 40;
    private static final int MIN_SEARCH_LIMIT = 1;
    private static final int MAX_SEARCH_LIMIT = 20;

    private final ZhengshenProperties properties;
    private final JsonMapper jsonMapper;
    private final AdminRegionCatalogService regionCatalogService;
    private final ConcurrentHashMap<Integer, RestClient> clientCache = new ConcurrentHashMap<>();

    public ReverseGeocoderService(
            ZhengshenProperties properties,
            JsonMapper jsonMapper,
            AdminRegionCatalogService regionCatalogService
    ) {
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.regionCatalogService = regionCatalogService;
    }

    public ReverseGeocodeResponse reverseGeocode(double lng, double lat) {
        if (Double.isNaN(lng) || Double.isNaN(lat) || Double.isInfinite(lng) || Double.isInfinite(lat)
                || lng < -180.0 || lng > 180.0 || lat < -90.0 || lat > 90.0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "经纬度超出合法 WGS-84 范围");
        }

        String mode = properties.getGeocoder().getMode();
        if ("amap".equalsIgnoreCase(mode)) {
            return reverseByAmapWithFallback(lng, lat);
        }
        return reverseByMock(lng, lat);
    }

    public LocationSearchResponse searchLocations(String keyword, String city, int limit) {
        if (keyword == null || keyword.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "搜索关键词不能为空");
        }
        String trimmedKeyword = keyword.trim();
        if (trimmedKeyword.length() > MAX_KEYWORD_LENGTH) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "搜索关键词长度不能超过 80 字符");
        }
        String trimmedCity = (city == null) ? "" : city.trim();
        if (trimmedCity.length() > MAX_CITY_LENGTH) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "城市过滤参数长度不能超过 40 字符");
        }
        if (limit < MIN_SEARCH_LIMIT || limit > MAX_SEARCH_LIMIT) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "返回条数 limit 必须在 1 至 20 之间");
        }

        String mode = properties.getGeocoder().getMode();
        if ("amap".equalsIgnoreCase(mode)) {
            return searchByAmapWithFallback(trimmedKeyword, trimmedCity, limit);
        }
        return new LocationSearchResponse(
                regionCatalogService.searchOffline(trimmedKeyword, trimmedCity, limit),
                "MOCK"
        );
    }

    private ReverseGeocodeResponse reverseByMock(double lng, double lat) {
        Optional<AdminRegionLookupResponse> nearest = regionCatalogService.findNearestDistrict(lng, lat);
        if (nearest.isPresent()) {
            AdminRegionLookupResponse region = nearest.get();
            return new ReverseGeocodeResponse(
                    String.format(Locale.ROOT, "%s附近(%.5f, %.5f)", region.fullName(), lng, lat),
                    region.code(),
                    region.district(),
                    region.city(),
                    region.province(),
                    "MOCK"
            );
        }
        return new ReverseGeocodeResponse(
                String.format(Locale.ROOT, "坐标位置(%.5f, %.5f)", lng, lat),
                "000000",
                "未知辖区",
                "",
                "",
                "MOCK"
        );
    }

    private ReverseGeocodeResponse reverseByAmapWithFallback(double lng, double lat) {
        String apiKey = properties.getGeocoder().getAmapApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return buildFallback(lng, lat);
        }

        CoordinateConverter.Gcj02Point gcj = CoordinateConverter.wgs84ToGcj02(lng, lat);
        String locationParam = String.format(Locale.ROOT, "%.6f,%.6f", gcj.lng(), gcj.lat());
        URI uri = UriComponentsBuilder.fromUriString(properties.getGeocoder().getAmapBaseUrl())
                .path("/v3/geocode/regeo")
                .queryParam("key", "{key}")
                .queryParam("location", "{location}")
                .queryParam("extensions", "base")
                .buildAndExpand(Map.of("key", apiKey, "location", locationParam))
                .encode(StandardCharsets.UTF_8)
                .toUri();

        int timeoutSec = Math.max(1, properties.getGeocoder().getTimeoutSeconds());
        RestClient client = getOrCreateClient(timeoutSec);

        try {
            String body = client.get().uri(uri).retrieve().body(String.class);
            if (body == null || body.isBlank()) {
                return buildFallback(lng, lat);
            }
            JsonNode root = jsonMapper.readTree(body);
            if (!"1".equals(textValue(root.get("status")))) {
                return buildFallback(lng, lat);
            }
            JsonNode regeocode = root.get("regeocode");
            if (regeocode == null || regeocode.isNull()) {
                return buildFallback(lng, lat);
            }
            String formattedAddress = textValue(regeocode.get("formatted_address"));
            JsonNode comp = regeocode.get("addressComponent");
            String adcode = comp != null ? textValue(comp.get("adcode")) : "";
            String district = comp != null ? textValue(comp.get("district")) : "";
            String province = comp != null ? textValue(comp.get("province")) : "";
            String city = comp != null ? textValue(comp.get("city")) : "";
            if (formattedAddress.isBlank()) {
                return buildFallback(lng, lat);
            }

            Optional<AdminRegionLookupResponse> matched = regionCatalogService.findByCode(adcode);
            if (matched.isEmpty() && adcode.isBlank()) {
                matched = regionCatalogService.findNearestDistrict(lng, lat);
            }
            if (matched.isPresent()) {
                AdminRegionLookupResponse ref = matched.get();
                if (adcode.isBlank()) {
                    adcode = ref.code();
                }
                if (province.isBlank()) {
                    province = ref.province();
                }
                if (city.isBlank()) {
                    city = ref.city();
                }
                if (district.isBlank()) {
                    district = ref.district();
                }
            }
            if (city.isBlank()) {
                city = province;
            }
            return new ReverseGeocodeResponse(
                    formattedAddress,
                    adcode.isBlank() ? "000000" : adcode,
                    district.isBlank() ? "未知辖区" : district,
                    city,
                    province,
                    "AMAP"
            );
        } catch (Exception ex) {
            log.warn(
                    "AMap reverse geocode failed, falling back: type={}, detail={}",
                    ex.getClass().getSimpleName(),
                    summarizeErrorSafely(ex, apiKey)
            );
            return buildFallback(lng, lat);
        }
    }

    private LocationSearchResponse searchByAmapWithFallback(String keyword, String city, int limit) {
        String apiKey = properties.getGeocoder().getAmapApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return new LocationSearchResponse(
                    regionCatalogService.searchOffline(keyword, city, limit),
                    "FALLBACK"
            );
        }

        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(properties.getGeocoder().getAmapBaseUrl())
                .path("/v3/place/text")
                .queryParam("key", "{key}")
                .queryParam("keywords", "{keywords}")
                .queryParam("offset", "{offset}")
                .queryParam("page", "1")
                .queryParam("extensions", "base");
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("key", apiKey);
        vars.put("keywords", keyword);
        vars.put("offset", limit);
        if (!city.isBlank()) {
            builder.queryParam("city", "{city}");
            vars.put("city", city);
        }
        URI uri = builder.buildAndExpand(vars).encode(StandardCharsets.UTF_8).toUri();

        int timeoutSec = Math.max(1, properties.getGeocoder().getTimeoutSeconds());
        RestClient client = getOrCreateClient(timeoutSec);

        try {
            String body = client.get().uri(uri).retrieve().body(String.class);
            if (body == null || body.isBlank()) {
                return buildSearchFallback(keyword, city, limit);
            }
            JsonNode root = jsonMapper.readTree(body);
            if (!"1".equals(textValue(root.get("status")))) {
                return buildSearchFallback(keyword, city, limit);
            }
            JsonNode pois = root.get("pois");
            if (pois == null || !pois.isArray()) {
                return new LocationSearchResponse(List.of(), "AMAP");
            }
            List<LocationSearchItem> items = new ArrayList<>();
            for (JsonNode poi : pois) {
                if (items.size() >= limit) {
                    break;
                }
                double[] gcjPair = parseLngLatPair(textValue(poi.get("location")));
                if (gcjPair == null) {
                    continue;
                }
                CoordinateConverter.Wgs84Point wgs = CoordinateConverter.gcj02ToWgs84(gcjPair[0], gcjPair[1]);
                double wgsLng = round6(wgs.lng());
                double wgsLat = round6(wgs.lat());

                String name = textValue(poi.get("name"));
                if (name.isBlank()) {
                    continue;
                }
                String pname = textValue(poi.get("pname"));
                String cityname = textValue(poi.get("cityname"));
                String adname = textValue(poi.get("adname"));
                String adcode = textValue(poi.get("adcode"));
                String rawAddr = textValue(poi.get("address"));

                Optional<AdminRegionLookupResponse> matched = regionCatalogService.findByCode(adcode);
                if (matched.isEmpty()) {
                    matched = regionCatalogService.findNearestDistrict(wgsLng, wgsLat);
                }
                if (matched.isPresent()) {
                    AdminRegionLookupResponse ref = matched.get();
                    if (adcode.isBlank()) {
                        adcode = ref.code();
                    }
                    if (pname.isBlank()) {
                        pname = ref.province();
                    }
                    if (cityname.isBlank()) {
                        cityname = ref.city();
                    }
                    if (adname.isBlank()) {
                        adname = ref.district();
                    }
                }
                if (cityname.isBlank()) {
                    cityname = pname;
                }
                String address = buildPoiAddress(pname, cityname, adname, rawAddr, name);
                items.add(new LocationSearchItem(
                        name,
                        address,
                        adcode.isBlank() ? "000000" : adcode,
                        adname.isBlank() ? "未知辖区" : adname,
                        cityname,
                        pname,
                        wgsLng,
                        wgsLat
                ));
            }
            return new LocationSearchResponse(items, "AMAP");
        } catch (Exception ex) {
            log.warn(
                    "AMap place search failed, falling back: type={}, detail={}",
                    ex.getClass().getSimpleName(),
                    summarizeErrorSafely(ex, apiKey)
            );
            return buildSearchFallback(keyword, city, limit);
        }
    }

    private LocationSearchResponse buildSearchFallback(String keyword, String city, int limit) {
        return new LocationSearchResponse(
                regionCatalogService.searchOffline(keyword, city, limit),
                "FALLBACK"
        );
    }

    private String buildPoiAddress(String province, String city, String district, String rawAddr, String name) {
        StringBuilder sb = new StringBuilder();
        if (!province.isBlank()) {
            sb.append(province);
        }
        if (!city.isBlank() && !city.equals(province)) {
            sb.append(city);
        }
        if (!district.isBlank() && !district.equals(city)) {
            sb.append(district);
        }
        if (!rawAddr.isBlank()) {
            sb.append(rawAddr);
        } else if (!name.isBlank()) {
            sb.append(name);
        }
        return sb.length() == 0 ? name : sb.toString();
    }

    private double[] parseLngLatPair(String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        String[] parts = location.split(",");
        if (parts.length != 2) {
            return null;
        }
        try {
            double lng = Double.parseDouble(parts[0].trim());
            double lat = Double.parseDouble(parts[1].trim());
            if (!Double.isFinite(lng) || !Double.isFinite(lat)
                    || lng < -180.0 || lng > 180.0 || lat < -90.0 || lat > 90.0) {
                return null;
            }
            return new double[]{lng, lat};
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private double round6(double value) {
        return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP).doubleValue();
    }

    private RestClient getOrCreateClient(int timeoutSec) {
        return clientCache.computeIfAbsent(timeoutSec, sec -> {
            SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
            requestFactory.setConnectTimeout(Duration.ofSeconds(sec));
            requestFactory.setReadTimeout(Duration.ofSeconds(sec));
            return RestClient.builder().requestFactory(requestFactory).build();
        });
    }

    private String summarizeErrorSafely(Exception ex, String apiKey) {
        if (ex instanceof RestClientResponseException responseEx) {
            return "HTTP " + responseEx.getStatusCode().value();
        }
        String raw = ex.getCause() != null ? ex.getCause().getClass().getSimpleName() : ex.getMessage();
        if (raw == null || raw.isBlank()) {
            return "unavailable";
        }
        String sanitized = KEY_QUERY_PATTERN.matcher(raw).replaceAll("$1***");
        if (apiKey != null && !apiKey.isEmpty()) {
            sanitized = sanitized.replace(apiKey, "***");
            String encodedKey = URLEncoder.encode(apiKey, StandardCharsets.UTF_8);
            if (!encodedKey.isEmpty()) {
                sanitized = sanitized.replace(encodedKey, "***");
            }
        }
        return sanitized.length() > 160 ? sanitized.substring(0, 160) : sanitized;
    }

    private ReverseGeocodeResponse buildFallback(double lng, double lat) {
        Optional<AdminRegionLookupResponse> nearest = regionCatalogService.findNearestDistrict(lng, lat);
        if (nearest.isPresent()) {
            AdminRegionLookupResponse region = nearest.get();
            return new ReverseGeocodeResponse(
                    String.format(Locale.ROOT, "%s附近(%.6f, %.6f)", region.fullName(), lng, lat),
                    region.code(),
                    region.district(),
                    region.city(),
                    region.province(),
                    "FALLBACK"
            );
        }
        return new ReverseGeocodeResponse(
                String.format(Locale.ROOT, "坐标位置(%.6f, %.6f)", lng, lat),
                "000000",
                "未知辖区",
                "",
                "",
                "FALLBACK"
        );
    }

    private String textValue(JsonNode node) {
        if (node == null || node.isNull() || node.isArray() || node.isObject()) {
            return "";
        }
        String text = node.asString();
        return text == null ? "" : text.trim();
    }
}
