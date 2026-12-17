package com.zhengshen.media;

import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.UserRole;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.security.AuthenticatedUser;
import com.zhengshen.storage.MediaStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.util.List;

@RestController
@RequestMapping("/api/v1/media")
public class MediaController {

    private static final Logger log = LoggerFactory.getLogger(MediaController.class);

    private final EvidenceMediaMapper evidenceMediaMapper;
    private final EvidencePackageMapper evidencePackageMapper;
    private final MediaStorageService mediaStorageService;
    private final JsonMapper jsonMapper;

    public MediaController(
            EvidenceMediaMapper evidenceMediaMapper,
            EvidencePackageMapper evidencePackageMapper,
            MediaStorageService mediaStorageService,
            JsonMapper jsonMapper
    ) {
        this.evidenceMediaMapper = evidenceMediaMapper;
        this.evidencePackageMapper = evidencePackageMapper;
        this.mediaStorageService = mediaStorageService;
        this.jsonMapper = jsonMapper;
    }

    @RequestMapping(value = "/{mediaId}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<Resource> streamMedia(
            @PathVariable Long mediaId,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            HttpMethod method
    ) {
        EvidenceMedia media = loadAuthorizedMedia(mediaId, currentUser);
        return buildRangeResponse(media.getStorageKey(), media.getMimeType(), rangeHeader, HttpMethod.HEAD.equals(method));
    }

    @RequestMapping(value = "/{mediaId}/keyframes/{index}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<Resource> streamKeyframe(
            @PathVariable Long mediaId,
            @PathVariable int index,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
            @AuthenticationPrincipal AuthenticatedUser currentUser,
            HttpMethod method
    ) {
        EvidenceMedia media = loadAuthorizedMedia(mediaId, currentUser);
        if (!MediaType.VIDEO.name().equals(media.getMediaType())
                || media.getKeyframesJson() == null
                || media.getKeyframesJson().isBlank()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "该媒体不包含视频关键帧");
        }
        List<KeyframeRecord> keyframes = parseKeyframes(media.getKeyframesJson());
        KeyframeRecord matched = keyframes.stream()
                .filter(k -> k.index() == index)
                .findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "视频关键帧索引不存在"));
        return buildRangeResponse(matched.storageKey(), "image/jpeg", rangeHeader, HttpMethod.HEAD.equals(method));
    }

    private EvidenceMedia loadAuthorizedMedia(Long mediaId, AuthenticatedUser currentUser) {
        if (currentUser == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "未认证的媒体访问请求");
        }
        EvidenceMedia media = evidenceMediaMapper.selectById(mediaId);
        if (media == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体记录不存在");
        }
        EvidencePackage pkg = evidencePackageMapper.selectById(media.getPackageId());
        if (pkg == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "所属证据包不存在");
        }
        if (currentUser.role() == UserRole.ROLE_CITIZEN && !pkg.getReporterId().equals(currentUser.id())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权限访问他人提交的媒体资源");
        }
        return media;
    }

    private ResponseEntity<Resource> buildRangeResponse(
            String storageKey,
            String mimeType,
            String rangeHeader,
            boolean headRequest
    ) {
        long totalLength = mediaStorageService.getSize(storageKey);
        org.springframework.http.MediaType contentType = parseMediaType(mimeType);

        if (rangeHeader == null || rangeHeader.isBlank()) {
            ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                    .contentType(contentType)
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .contentLength(totalLength);
            if (headRequest || totalLength == 0) {
                return builder.build();
            }
            return builder.body(new StorageRangeResource(mediaStorageService, storageKey, 0L, totalLength - 1, totalLength));
        }

        if (totalLength == 0) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */0")
                    .build();
        }

        List<HttpRange> ranges;
        try {
            ranges = HttpRange.parseRanges(rangeHeader);
        } catch (IllegalArgumentException ex) {
            log.debug("Invalid Range header value: {}", rangeHeader, ex);
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + totalLength)
                    .build();
        }

        if (ranges.isEmpty()) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + totalLength)
                    .build();
        }

        HttpRange firstRange = ranges.getFirst();
        long start = firstRange.getRangeStart(totalLength);
        long end = firstRange.getRangeEnd(totalLength);
        if (start < 0 || start >= totalLength || end < start) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + totalLength)
                    .build();
        }
        long clampedEnd = Math.min(end, totalLength - 1);
        long sliceLength = clampedEnd - start + 1;

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                .contentType(contentType)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + clampedEnd + "/" + totalLength)
                .contentLength(sliceLength);
        if (headRequest) {
            return builder.build();
        }
        return builder.body(new StorageRangeResource(mediaStorageService, storageKey, start, clampedEnd, sliceLength));
    }

    private List<KeyframeRecord> parseKeyframes(String json) {
        try {
            return jsonMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            log.debug("Failed to parse keyframes JSON", ex);
            return List.of();
        }
    }

    private org.springframework.http.MediaType parseMediaType(String mimeType) {
        try {
            return org.springframework.http.MediaType.parseMediaType(mimeType);
        } catch (Exception ex) {
            log.debug("Failed to parse media MIME type: {}", mimeType, ex);
            return org.springframework.http.MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private static final class StorageRangeResource extends AbstractResource {

        private final MediaStorageService storageService;
        private final String storageKey;
        private final long startInclusive;
        private final long endInclusive;
        private final long contentLength;

        private StorageRangeResource(
                MediaStorageService storageService,
                String storageKey,
                long startInclusive,
                long endInclusive,
                long contentLength
        ) {
            this.storageService = storageService;
            this.storageKey = storageKey;
            this.startInclusive = startInclusive;
            this.endInclusive = endInclusive;
            this.contentLength = contentLength;
        }

        @Override
        public boolean exists() {
            return true;
        }

        @Override
        public boolean isReadable() {
            return true;
        }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public long contentLength() {
            return contentLength;
        }

        @Override
        public String getDescription() {
            return "media range [" + startInclusive + "-" + endInclusive + "]";
        }

        @Override
        public InputStream getInputStream() {
            return storageService.openRange(storageKey, startInclusive, endInclusive);
        }
    }
}
