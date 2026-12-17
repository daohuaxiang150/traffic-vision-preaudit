package com.zhengshen.storage;

import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.config.ZhengshenProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.InputStream;
import java.net.URI;
import java.time.Duration;

@Service
@ConditionalOnProperty(prefix = "zhengshen.storage", name = "type", havingValue = "rustfs")
public class RustFsMediaStorageService implements MediaStorageService {

    private static final Logger log = LoggerFactory.getLogger(RustFsMediaStorageService.class);

    private final S3Client s3Client;
    private final String bucket;
    private volatile boolean bucketReady;

    @Autowired
    public RustFsMediaStorageService(ZhengshenProperties properties) {
        ZhengshenProperties.Storage cfg = properties.getStorage();
        this.bucket = cfg.getRustfsBucket();
        ClientOverrideConfiguration overrideConfig = ClientOverrideConfiguration.builder()
                .apiCallTimeout(Duration.ofSeconds(30))
                .apiCallAttemptTimeout(Duration.ofSeconds(10))
                .build();
        this.s3Client = S3Client.builder()
                .endpointOverride(URI.create(cfg.getRustfsEndpoint()))
                .region(Region.US_EAST_1)
                .forcePathStyle(true)
                .overrideConfiguration(overrideConfig)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(cfg.getRustfsAccessKey(), cfg.getRustfsSecretKey())
                ))
                .build();
    }

    RustFsMediaStorageService(S3Client s3Client, String bucket) {
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    @PreDestroy
    public void close() {
        try {
            s3Client.close();
        } catch (Exception ex) {
            log.debug("Failed to close S3 client cleanly", ex);
        }
    }

    @Override
    public void store(String storageKey, byte[] content, String contentType) {
        validateStorageKey(storageKey);
        ensureBucketExists();
        if (exists(storageKey)) {
            throw new BusinessException(ErrorCode.STATE_CONFLICT, "媒体对象已存在且禁止覆盖");
        }
        try {
            PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(storageKey)
                    .contentType(contentType)
                    .contentLength((long) content.length)
                    .build();
            s3Client.putObject(request, RequestBody.fromBytes(content));
        } catch (S3Exception | SdkClientException ex) {
            log.warn("Failed to store object in RustFS for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "写入对象存储失败");
        }
    }

    @Override
    public byte[] readAll(String storageKey) {
        validateStorageKey(storageKey);
        try {
            GetObjectRequest request = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(storageKey)
                    .build();
            ResponseBytes<GetObjectResponse> bytes = s3Client.getObjectAsBytes(request);
            return bytes.asByteArray();
        } catch (NoSuchKeyException ex) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体对象不存在");
        } catch (S3Exception ex) {
            if (ex.statusCode() == 404) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "媒体对象不存在");
            }
            log.warn("Failed to read object from RustFS for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "读取对象存储失败");
        } catch (SdkClientException ex) {
            log.warn("RustFS client error while reading key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "读取对象存储失败");
        }
    }

    @Override
    public byte[] readRange(String storageKey, long startInclusive, long endInclusive) {
        validateStorageKey(storageKey);
        validateRangeBounds(startInclusive, endInclusive, true);
        try {
            GetObjectRequest request = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(storageKey)
                    .range("bytes=" + startInclusive + "-" + endInclusive)
                    .build();
            ResponseBytes<GetObjectResponse> bytes = s3Client.getObjectAsBytes(request);
            return bytes.asByteArray();
        } catch (NoSuchKeyException ex) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体对象不存在");
        } catch (S3Exception ex) {
            if (ex.statusCode() == 404) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "媒体对象不存在");
            }
            if (ex.statusCode() == 416) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "非法的字节范围请求");
            }
            log.warn("Failed to read object range from RustFS for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "分段读取对象存储失败");
        } catch (SdkClientException ex) {
            log.warn("RustFS client error while reading range for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "分段读取对象存储失败");
        }
    }

    @Override
    public InputStream openRange(String storageKey, long startInclusive, long endInclusive) {
        validateStorageKey(storageKey);
        validateRangeBounds(startInclusive, endInclusive, false);
        try {
            GetObjectRequest request = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(storageKey)
                    .range("bytes=" + startInclusive + "-" + endInclusive)
                    .build();
            ResponseInputStream<GetObjectResponse> stream = s3Client.getObject(request);
            return stream;
        } catch (NoSuchKeyException ex) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体对象不存在");
        } catch (S3Exception ex) {
            if (ex.statusCode() == 404) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "媒体对象不存在");
            }
            if (ex.statusCode() == 416) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "非法的字节范围请求");
            }
            log.warn("Failed to open object range stream from RustFS for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "分段读取对象存储失败");
        } catch (SdkClientException ex) {
            log.warn("RustFS client error while opening range stream for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "分段读取对象存储失败");
        }
    }

    @Override
    public long getSize(String storageKey) {
        validateStorageKey(storageKey);
        try {
            HeadObjectRequest request = HeadObjectRequest.builder()
                    .bucket(bucket)
                    .key(storageKey)
                    .build();
            return s3Client.headObject(request).contentLength();
        } catch (NoSuchKeyException ex) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体对象不存在");
        } catch (S3Exception ex) {
            if (ex.statusCode() == 404) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "媒体对象不存在");
            }
            log.warn("Failed to head object in RustFS for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "获取对象元数据失败");
        } catch (SdkClientException ex) {
            log.warn("RustFS client error while heading key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "获取对象元数据失败");
        }
    }

    @Override
    public boolean exists(String storageKey) {
        validateStorageKey(storageKey);
        try {
            s3Client.headObject(HeadObjectRequest.builder().bucket(bucket).key(storageKey).build());
            return true;
        } catch (NoSuchKeyException ex) {
            return false;
        } catch (S3Exception ex) {
            if (ex.statusCode() == 404) {
                return false;
            }
            log.warn("Failed to check object existence in RustFS for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "检查对象存在性失败");
        } catch (SdkClientException ex) {
            log.warn("RustFS client error while checking existence for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "检查对象存在性失败");
        }
    }

    @Override
    public void deleteQuietly(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return;
        }
        try {
            validateStorageKey(storageKey);
            s3Client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(storageKey).build());
        } catch (Exception ex) {
            log.debug("Failed to delete object from RustFS for key {}", storageKey, ex);
        }
    }

    private void ensureBucketExists() {
        if (bucketReady) {
            return;
        }
        synchronized (this) {
            if (bucketReady) {
                return;
            }
            try {
                s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            } catch (NoSuchBucketException ex) {
                createBucketIdempotent();
            } catch (S3Exception ex) {
                if (ex.statusCode() == 404) {
                    createBucketIdempotent();
                } else {
                    log.warn("Failed to initialize RustFS bucket {}", bucket, ex);
                    throw new BusinessException(ErrorCode.INTERNAL_ERROR, "初始化对象存储桶失败");
                }
            } catch (SdkClientException ex) {
                log.warn("RustFS client error while checking bucket {}", bucket, ex);
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "初始化对象存储桶失败");
            }
            bucketReady = true;
        }
    }

    private void createBucketIdempotent() {
        try {
            s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
        } catch (BucketAlreadyOwnedByYouException ex) {
            log.debug("RustFS bucket {} already exists and is owned by current credentials", bucket);
        } catch (S3Exception ex) {
            if (ex.statusCode() == 409) {
                log.debug("RustFS bucket {} creation returned 409 conflict, continuing", bucket);
                return;
            }
            log.warn("Failed to create RustFS bucket {}", bucket, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "初始化对象存储桶失败");
        } catch (SdkClientException ex) {
            log.warn("RustFS client error while creating bucket {}", bucket, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "初始化对象存储桶失败");
        }
    }

    private void validateStorageKey(String storageKey) {
        if (storageKey == null
                || storageKey.isBlank()
                || storageKey.indexOf('\0') >= 0
                || storageKey.contains("..")
                || storageKey.contains("\\")
                || storageKey.startsWith("/")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法存储路径");
        }
    }

    private void validateRangeBounds(long startInclusive, long endInclusive, boolean limitToIntMax) {
        if (startInclusive < 0 || endInclusive < startInclusive) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法的字节范围请求");
        }
        long length = endInclusive - startInclusive + 1;
        if (length <= 0 || (limitToIntMax && length > Integer.MAX_VALUE)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法的字节范围请求");
        }
    }
}
