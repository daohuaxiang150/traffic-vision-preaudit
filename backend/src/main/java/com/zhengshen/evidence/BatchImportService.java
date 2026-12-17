package com.zhengshen.evidence;

import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.evidence.dto.BatchImportResponse;
import com.zhengshen.evidence.dto.PackageSubmitResponse;
import com.zhengshen.media.MediaMagicValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Service
public class BatchImportService {

    public static final long MAX_ZIP_BYTES = 50L * 1024 * 1024;
    public static final long MAX_UNCOMPRESSED_BYTES = 150L * 1024 * 1024;
    public static final long MAX_TOTAL_REFERENCED_BYTES = MAX_UNCOMPRESSED_BYTES * 2;
    public static final long MAX_MANIFEST_BYTES = 2L * 1024 * 1024;
    public static final int MAX_ZIP_ENTRIES = 50;
    public static final int MAX_MANIFEST_PACKAGES = 50;
    private static final String MANIFEST_NAME = "manifest.json";
    private static final Logger log = LoggerFactory.getLogger(BatchImportService.class);

    private final EvidenceIngestionService evidenceIngestionService;
    private final MediaMagicValidator mediaMagicValidator;
    private final JsonMapper jsonMapper;

    public BatchImportService(
            EvidenceIngestionService evidenceIngestionService,
            MediaMagicValidator mediaMagicValidator,
            JsonMapper jsonMapper
    ) {
        this.evidenceIngestionService = evidenceIngestionService;
        this.mediaMagicValidator = mediaMagicValidator;
        this.jsonMapper = jsonMapper;
    }

    public BatchImportResponse importZip(byte[] zipBytes, Long operatorId) {
        if (zipBytes == null || zipBytes.length == 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "上传的 ZIP 文件为空");
        }
        return importZip(new ByteArrayInputStream(zipBytes), zipBytes.length, operatorId);
    }

    public BatchImportResponse importZip(InputStream zipStream, long declaredSize, Long operatorId) {
        if (zipStream == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "上传的 ZIP 文件为空");
        }
        if (declaredSize > MAX_ZIP_BYTES) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "单个 ZIP 压缩包不能超过 50MB");
        }

        Path tempDir = null;
        try {
            SizeLimitedInputStream limitedStream = new SizeLimitedInputStream(zipStream, MAX_ZIP_BYTES);
            PushbackInputStream pushbackStream = new PushbackInputStream(limitedStream, 4);
            byte[] header = pushbackStream.readNBytes(4);
            if (header.length == 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "上传的 ZIP 文件为空");
            }
            if (!mediaMagicValidator.isZipMagic(header)) {
                throw new BusinessException(ErrorCode.FILE_TYPE_INVALID, "文件不是合法的 ZIP 压缩包");
            }
            pushbackStream.unread(header);

            tempDir = Files.createTempDirectory("zhengshen-batch-");
            Map<String, Path> extractedFiles = extractFlatZipEntries(pushbackStream, tempDir);
            Path manifestPath = extractedFiles.get(MANIFEST_NAME);
            if (manifestPath == null || !Files.isRegularFile(manifestPath) || Files.size(manifestPath) == 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "ZIP 根目录缺少 manifest.json");
            }
            if (Files.size(manifestPath) > MAX_MANIFEST_BYTES) {
                throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "manifest.json 大小不能超过 2MB");
            }

            BatchManifest manifest = parseManifest(Files.readAllBytes(manifestPath));
            if (manifest == null || manifest.packages() == null || manifest.packages().isEmpty()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "manifest.json 中 packages 列表不能为空");
            }
            if (manifest.packages().size() > MAX_MANIFEST_PACKAGES) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "manifest.json 中证据包数量不能超过 50 个");
            }

            List<BatchImportResponse.BatchImportResultItem> results = new ArrayList<>(manifest.packages().size());
            int imported = 0;
            long[] totalReferencedBytes = new long[]{0L};

            for (int i = 0; i < manifest.packages().size(); i++) {
                ManifestPackage pkgDef = manifest.packages().get(i);
                try {
                    PackageSubmitResponse submitted = importSinglePackage(
                            pkgDef,
                            extractedFiles,
                            operatorId,
                            totalReferencedBytes
                    );
                    if (submitted.status() == PackageStatus.METADATA_PARSED) {
                        imported++;
                    }
                    results.add(new BatchImportResponse.BatchImportResultItem(
                            i,
                            submitted.packageId(),
                            submitted.packageNo(),
                            submitted.status().name(),
                            submitted.statusRemark()
                    ));
                } catch (BusinessException ex) {
                    results.add(new BatchImportResponse.BatchImportResultItem(
                            i,
                            null,
                            null,
                            "FAILED",
                            ex.getMessage()
                    ));
                } catch (Exception ex) {
                    log.warn("Batch import failed for package index {}", i, ex);
                    results.add(new BatchImportResponse.BatchImportResultItem(
                            i,
                            null,
                            null,
                            "FAILED",
                            "单包导入失败，请检查媒体文件与字段格式"
                    ));
                }
            }

            return new BatchImportResponse(imported, results);
        } catch (BusinessException ex) {
            throw ex;
        } catch (ZipSizeLimitExceededException ex) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "单个 ZIP 压缩包不能超过 50MB");
        } catch (IOException ex) {
            log.warn("Failed to process batch import ZIP", ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "处理 ZIP 文件失败");
        } finally {
            deleteDirectoryQuietly(tempDir);
        }
    }

    private PackageSubmitResponse importSinglePackage(
            ManifestPackage pkgDef,
            Map<String, Path> extractedFiles,
            Long operatorId,
            long[] totalReferencedBytes
    ) throws IOException {
        if (pkgDef == null || pkgDef.media() == null || pkgDef.media().isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "manifest 证据包缺少媒体清单");
        }
        if (pkgDef.media().size() < MediaMagicValidator.MIN_PACKAGE_FILES
                || pkgDef.media().size() > MediaMagicValidator.MAX_PACKAGE_FILES) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单个证据包须包含 1 至 10 个媒体文件");
        }

        List<ResolvedMediaRef> resolvedRefs = new ArrayList<>(pkgDef.media().size());
        Set<String> seenEntries = new HashSet<>(pkgDef.media().size());
        long packageBytes = 0L;
        for (ManifestMedia mediaRef : pkgDef.media()) {
            if (mediaRef == null || mediaRef.fileName() == null || mediaRef.fileName().isBlank()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "manifest 媒体条目缺少 fileName");
            }
            String entryName = mediaRef.fileName().trim();
            validateFlatEntryName(entryName);
            if (!seenEntries.add(entryName)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "单个证据包中不能重复引用同一媒体文件: " + entryName);
            }
            Path filePath = extractedFiles.get(entryName);
            if (filePath == null || !Files.isRegularFile(filePath)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "ZIP 中未找到 manifest 引用的文件: " + entryName);
            }
            MediaType declaredType = null;
            if (mediaRef.mediaType() != null && !mediaRef.mediaType().isBlank()) {
                try {
                    declaredType = MediaType.valueOf(mediaRef.mediaType().trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "非法媒体类型声明");
                }
            }
            long fileSize = Files.size(filePath);
            long maxAllowed = declaredType == MediaType.PHOTO
                    ? MediaMagicValidator.MAX_PHOTO_BYTES
                    : MediaMagicValidator.MAX_VIDEO_BYTES;
            if (fileSize > maxAllowed) {
                throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "文件 " + entryName + " 超过单文件大小限制");
            }
            packageBytes += fileSize;
            if (totalReferencedBytes[0] + packageBytes > MAX_TOTAL_REFERENCED_BYTES) {
                throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "批量导入累计引用媒体体积超出上限");
            }
            resolvedRefs.add(new ResolvedMediaRef(entryName, filePath, declaredType));
        }

        totalReferencedBytes[0] += packageBytes;

        List<EvidenceIngestionService.RawMediaUpload> uploads = new ArrayList<>(resolvedRefs.size());
        for (ResolvedMediaRef ref : resolvedRefs) {
            uploads.add(new EvidenceIngestionService.RawMediaUpload(
                    ref.entryName(),
                    Files.readAllBytes(ref.filePath()),
                    ref.declaredType()
            ));
        }

        return evidenceIngestionService.ingestPackage(
                operatorId,
                pkgDef.reportedPlate(),
                pkgDef.locationText(),
                pkgDef.districtCode(),
                pkgDef.gpsLng(),
                pkgDef.gpsLat(),
                pkgDef.description(),
                uploads
        );
    }

    private Map<String, Path> extractFlatZipEntries(InputStream inputStream, Path tempDir) {
        Map<String, Path> files = new LinkedHashMap<>();
        int entryCount = 0;
        long totalBytes = 0L;
        byte[] buffer = new byte[8192];

        try (ZipInputStream zis = new ZipInputStream(inputStream, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "ZIP 条目数量超过 50 个限制");
                }
                String name = entry.getName();
                if (entry.isDirectory()) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "ZIP 仅允许根目录平铺文件，禁止子目录");
                }
                validateFlatEntryName(name);
                if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "禁止嵌套 ZIP 文件: " + name);
                }
                if (files.containsKey(name)) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "ZIP 包含重复文件名: " + name);
                }

                Path target = tempDir.resolve(name).normalize();
                if (!target.startsWith(tempDir) || target.equals(tempDir)) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "检测到越界解压路径");
                }

                boolean isManifest = MANIFEST_NAME.equals(name);
                long entryBytes = 0L;
                byte[] entryHead = new byte[4];
                int headLen = 0;

                try (OutputStream out = Files.newOutputStream(target)) {
                    int read;
                    while ((read = zis.read(buffer)) != -1) {
                        if (headLen < 4) {
                            int copy = Math.min(4 - headLen, read);
                            System.arraycopy(buffer, 0, entryHead, headLen, copy);
                            headLen += copy;
                            if (headLen == 4 && mediaMagicValidator.isZipMagic(entryHead)) {
                                throw new BusinessException(ErrorCode.BAD_REQUEST, "禁止嵌套 ZIP 文件: " + name);
                            }
                        }
                        entryBytes += read;
                        if (isManifest && entryBytes > MAX_MANIFEST_BYTES) {
                            throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "manifest.json 大小不能超过 2MB");
                        }
                        totalBytes += read;
                        if (totalBytes > MAX_UNCOMPRESSED_BYTES) {
                            throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "ZIP 解压总字节数超过 150MB 限制");
                        }
                        out.write(buffer, 0, read);
                    }
                }
                files.put(name, target);
                zis.closeEntry();
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (ZipSizeLimitExceededException ex) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "单个 ZIP 压缩包不能超过 50MB");
        } catch (IllegalArgumentException ex) {
            log.debug("Invalid ZIP entry encoding or argument", ex);
            throw new BusinessException(ErrorCode.BAD_REQUEST, "ZIP 文件名编码或条目格式非法，请使用 UTF-8 编码");
        } catch (IOException ex) {
            if (ex.getCause() instanceof ZipSizeLimitExceededException) {
                throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "单个 ZIP 压缩包不能超过 50MB");
            }
            log.debug("Failed to extract ZIP entries", ex);
            throw new BusinessException(ErrorCode.BAD_REQUEST, "解析 ZIP 文件失败，请检查压缩包完整性");
        }
        return files;
    }

    private void validateFlatEntryName(String name) {
        if (name == null || name.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "ZIP 条目名称非法");
        }
        if (".".equals(name)
                || name.indexOf('\0') >= 0
                || name.contains("..")
                || name.startsWith("/")
                || name.startsWith("\\")
                || name.contains("/")
                || name.contains("\\")
                || name.contains(":")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "检测到非法路径或 Zip Slip 风险条目");
        }
    }

    private BatchManifest parseManifest(byte[] manifestBytes) {
        try {
            return jsonMapper.readValue(manifestBytes, BatchManifest.class);
        } catch (Exception ex) {
            log.debug("Failed to parse batch import manifest.json", ex);
            throw new BusinessException(ErrorCode.BAD_REQUEST, "manifest.json 格式非法");
        }
    }

    private void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ex) {
                    log.debug("Failed to delete temporary batch import file", ex);
                }
            });
        } catch (IOException ex) {
            log.debug("Failed to walk temporary batch import directory", ex);
        }
    }

    private record ResolvedMediaRef(String entryName, Path filePath, MediaType declaredType) {
    }

    private static final class ZipSizeLimitExceededException extends IOException {
    }

    private static final class SizeLimitedInputStream extends FilterInputStream {

        private final long maxBytes;
        private long bytesRead;

        private SizeLimitedInputStream(InputStream in, long maxBytes) {
            super(in);
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int value = in.read();
            if (value != -1) {
                incrementAndCheck(1);
            }
            return value;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int read = in.read(b, off, len);
            if (read > 0) {
                incrementAndCheck(read);
            }
            return read;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = in.skip(n);
            if (skipped > 0) {
                incrementAndCheck(skipped);
            }
            return skipped;
        }

        private void incrementAndCheck(long delta) throws ZipSizeLimitExceededException {
            bytesRead += delta;
            if (bytesRead > maxBytes) {
                throw new ZipSizeLimitExceededException();
            }
        }
    }

    public record BatchManifest(List<ManifestPackage> packages) {
    }

    public record ManifestPackage(
            String reportedPlate,
            String locationText,
            String districtCode,
            BigDecimal gpsLng,
            BigDecimal gpsLat,
            String description,
            List<ManifestMedia> media
    ) {
    }

    public record ManifestMedia(
            String fileName,
            String mediaType
    ) {
    }
}
