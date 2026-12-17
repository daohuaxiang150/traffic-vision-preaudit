package com.zhengshen.location;

import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.common.util.HaversineCalculator;
import com.zhengshen.location.LocationDtos.AdminRegionLookupResponse;
import com.zhengshen.location.LocationDtos.AdminRegionNode;
import com.zhengshen.location.LocationDtos.LocationSearchItem;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
public class AdminRegionCatalogService {

    private static final String DATASET_RESOURCE = "data/cn_regions.json";
    private static final Pattern SIX_DIGIT_CODE = Pattern.compile("^[0-9]{6}$");
    public static final double DEFAULT_MAX_MATCH_DISTANCE_KM = 500.0;

    private final List<AdminRegionNode> tree;
    private final Map<String, AdminRegionLookupResponse> lookupByCode;
    private final List<AdminRegionLookupResponse> leafEntries;
    private final List<AdminRegionLookupResponse> allEntries;

    public AdminRegionCatalogService(JsonMapper jsonMapper) {
        List<RawRegionRecord> rawRecords = loadRawRecords(jsonMapper);
        Map<String, RawRegionRecord> rawByCode = new LinkedHashMap<>(rawRecords.size() * 2);
        Map<String, List<RawRegionRecord>> childrenMap = new LinkedHashMap<>();
        List<RawRegionRecord> roots = new ArrayList<>();

        for (RawRegionRecord record : rawRecords) {
            rawByCode.put(record.code(), record);
            if (record.parentCode() == null || record.parentCode().isBlank()) {
                roots.add(record);
            } else {
                childrenMap.computeIfAbsent(record.parentCode(), k -> new ArrayList<>()).add(record);
            }
        }

        List<AdminRegionNode> builtTree = new ArrayList<>(roots.size());
        for (RawRegionRecord root : roots) {
            builtTree.add(buildNode(root, childrenMap));
        }
        this.tree = Collections.unmodifiableList(builtTree);

        Map<String, AdminRegionLookupResponse> lookup = new LinkedHashMap<>(rawRecords.size() * 2);
        List<AdminRegionLookupResponse> leaves = new ArrayList<>();
        List<AdminRegionLookupResponse> all = new ArrayList<>(rawRecords.size());

        for (RawRegionRecord record : rawRecords) {
            List<RawRegionRecord> chain = resolveChain(record, rawByCode);
            List<String> pathCodes = new ArrayList<>(chain.size());
            List<String> pathNames = new ArrayList<>(chain.size());
            for (RawRegionRecord item : chain) {
                pathCodes.add(item.code());
                pathNames.add(item.name());
            }
            String province = chain.get(0).name();
            String city;
            String district;
            if (chain.size() == 1) {
                city = province;
                district = province;
            } else if (chain.size() == 2) {
                RawRegionRecord second = chain.get(1);
                if (second.level() == 3) {
                    city = province;
                    district = second.name();
                } else {
                    city = second.name();
                    district = second.name();
                }
            } else {
                city = chain.get(1).name();
                district = chain.get(chain.size() - 1).name();
            }
            String fullName = String.join("", pathNames);
            AdminRegionLookupResponse entry = new AdminRegionLookupResponse(
                    record.code(),
                    record.name(),
                    record.parentCode(),
                    record.level(),
                    fullName,
                    province,
                    city,
                    district,
                    Collections.unmodifiableList(pathCodes),
                    Collections.unmodifiableList(pathNames),
                    record.centerLng(),
                    record.centerLat()
            );
            lookup.put(record.code(), entry);
            all.add(entry);
            List<RawRegionRecord> kids = childrenMap.get(record.code());
            if (kids == null || kids.isEmpty()) {
                leaves.add(entry);
            }
        }

        this.lookupByCode = Collections.unmodifiableMap(lookup);
        this.leafEntries = Collections.unmodifiableList(leaves);
        this.allEntries = Collections.unmodifiableList(all);
    }

    public List<AdminRegionNode> getTree() {
        return tree;
    }

    public int totalCount() {
        return allEntries.size();
    }

    public int leafCount() {
        return leafEntries.size();
    }

    public Optional<AdminRegionLookupResponse> findByCode(String code) {
        if (code == null) {
            return Optional.empty();
        }
        String trimmed = code.trim();
        if (!SIX_DIGIT_CODE.matcher(trimmed).matches()) {
            return Optional.empty();
        }
        return Optional.ofNullable(lookupByCode.get(trimmed));
    }

    public AdminRegionLookupResponse requireByCode(String code) {
        if (code == null || !SIX_DIGIT_CODE.matcher(code.trim()).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "行政区划编码必须为 6 位数字");
        }
        AdminRegionLookupResponse found = lookupByCode.get(code.trim());
        if (found == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "未找到对应的行政区划编码: " + code.trim());
        }
        return found;
    }

    public Optional<AdminRegionLookupResponse> findNearestDistrict(double wgsLng, double wgsLat) {
        return findNearestDistrict(wgsLng, wgsLat, DEFAULT_MAX_MATCH_DISTANCE_KM);
    }

    public Optional<AdminRegionLookupResponse> findNearestDistrict(double wgsLng, double wgsLat, double maxDistanceKm) {
        if (Double.isNaN(wgsLng) || Double.isNaN(wgsLat) || Double.isInfinite(wgsLng) || Double.isInfinite(wgsLat)) {
            return Optional.empty();
        }
        if (CoordinateConverter.isOutOfChina(wgsLng, wgsLat)) {
            return Optional.empty();
        }
        double maxMeters = Math.max(1.0, maxDistanceKm) * 1000.0;
        AdminRegionLookupResponse best = null;
        double bestMeters = Double.MAX_VALUE;
        for (AdminRegionLookupResponse candidate : leafEntries) {
            double dist = HaversineCalculator.distanceMeters(
                    wgsLat,
                    wgsLng,
                    candidate.centerLat(),
                    candidate.centerLng()
            );
            if (dist < bestMeters) {
                bestMeters = dist;
                best = candidate;
            }
        }
        if (best == null || bestMeters > maxMeters) {
            return Optional.empty();
        }
        return Optional.of(best);
    }

    public List<LocationSearchItem> searchOffline(String keyword, String cityFilter, int limit) {
        if (keyword == null || keyword.isBlank() || limit <= 0) {
            return List.of();
        }
        String q = keyword.trim().toLowerCase(Locale.ROOT);
        String city = (cityFilter == null || cityFilter.isBlank()) ? "" : cityFilter.trim().toLowerCase(Locale.ROOT);

        List<ScoredRegion> scored = new ArrayList<>();
        for (AdminRegionLookupResponse entry : allEntries) {
            if (!city.isEmpty() && !matchesCityFilter(entry, city)) {
                continue;
            }
            int score = scoreMatch(entry, q);
            if (score > 0) {
                scored.add(new ScoredRegion(entry, score));
            }
        }

        scored.sort(Comparator.comparingInt(ScoredRegion::score).reversed()
                .thenComparingInt(s -> -s.entry().level())
                .thenComparing(s -> s.entry().code()));

        int max = Math.min(limit, scored.size());
        List<LocationSearchItem> items = new ArrayList<>(max);
        for (int i = 0; i < max; i++) {
            AdminRegionLookupResponse e = scored.get(i).entry();
            items.add(new LocationSearchItem(
                    e.name(),
                    e.fullName() + "中心附近",
                    e.code(),
                    e.district(),
                    e.city(),
                    e.province(),
                    e.centerLng(),
                    e.centerLat()
            ));
        }
        return items;
    }

    private boolean matchesCityFilter(AdminRegionLookupResponse entry, String cityLower) {
        if (entry.code().equals(cityLower)) {
            return true;
        }
        if (cityLower.length() == 6 && cityLower.endsWith("00") && entry.code().startsWith(cityLower.substring(0, 4))) {
            return true;
        }
        return entry.city().toLowerCase(Locale.ROOT).contains(cityLower)
                || entry.province().toLowerCase(Locale.ROOT).contains(cityLower);
    }

    private int scoreMatch(AdminRegionLookupResponse entry, String queryLower) {
        String code = entry.code();
        String name = entry.name().toLowerCase(Locale.ROOT);
        String full = entry.fullName().toLowerCase(Locale.ROOT);
        if (code.equals(queryLower) || name.equals(queryLower)) {
            return 100;
        }
        if (name.startsWith(queryLower) || code.startsWith(queryLower)) {
            return 80;
        }
        if (name.contains(queryLower)) {
            return 60;
        }
        if (full.contains(queryLower)) {
            return 40;
        }
        if (queryLower.length() >= 2 && containsAnyToken(full, queryLower)) {
            return 25;
        }
        return 0;
    }

    private boolean containsAnyToken(String fullLower, String queryLower) {
        String[] parts = queryLower.split("[\\s,/]+");
        if (parts.length <= 1) {
            return false;
        }
        for (String part : parts) {
            if (!part.isBlank() && !fullLower.contains(part)) {
                return false;
            }
        }
        return true;
    }

    private AdminRegionNode buildNode(
            RawRegionRecord current,
            Map<String, List<RawRegionRecord>> childrenMap
    ) {
        List<RawRegionRecord> rawChildren = childrenMap.getOrDefault(current.code(), List.of());
        List<AdminRegionNode> children = new ArrayList<>(rawChildren.size());
        for (RawRegionRecord child : rawChildren) {
            children.add(buildNode(child, childrenMap));
        }
        return new AdminRegionNode(
                current.code(),
                current.name(),
                current.level(),
                current.centerLng(),
                current.centerLat(),
                Collections.unmodifiableList(children)
        );
    }

    private List<RawRegionRecord> resolveChain(
            RawRegionRecord leaf,
            Map<String, RawRegionRecord> rawByCode
    ) {
        List<RawRegionRecord> reversed = new ArrayList<>(3);
        RawRegionRecord cursor = leaf;
        int guard = 0;
        while (cursor != null && guard < 6) {
            reversed.add(cursor);
            String parentCode = cursor.parentCode();
            cursor = (parentCode == null || parentCode.isBlank()) ? null : rawByCode.get(parentCode);
            guard++;
        }
        Collections.reverse(reversed);
        return reversed;
    }

    private List<RawRegionRecord> loadRawRecords(JsonMapper jsonMapper) {
        ClassPathResource resource = new ClassPathResource(DATASET_RESOURCE);
        try (InputStream in = resource.getInputStream()) {
            List<RawRegionRecord> loaded = jsonMapper.readValue(in, new TypeReference<>() {
            });
            return loaded == null ? List.of() : loaded;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load classpath:" + DATASET_RESOURCE, ex);
        }
    }

    private record RawRegionRecord(
            String code,
            String name,
            String parentCode,
            int level,
            double centerLng,
            double centerLat
    ) {
    }

    private record ScoredRegion(AdminRegionLookupResponse entry, int score) {
    }
}
