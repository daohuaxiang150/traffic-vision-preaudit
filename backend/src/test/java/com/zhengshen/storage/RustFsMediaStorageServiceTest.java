package com.zhengshen.storage;

import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RustFsMediaStorageServiceTest {

    private static final String BUCKET = "zhengshen-test";

    @Mock
    private S3Client s3Client;

    private RustFsMediaStorageService storageService;

    @BeforeEach
    void setUp() {
        storageService = new RustFsMediaStorageService(s3Client, BUCKET);
    }

    @Test
    void storeCreatesBucketOn404AndTolerates409ConflictAndCachesReadyState() {
        when(s3Client.headBucket(any(HeadBucketRequest.class)))
                .thenThrow(NoSuchBucketException.builder().message("missing").build());
        when(s3Client.createBucket(any(CreateBucketRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(409).message("conflict").build());
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("absent").build());
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        byte[] data = "payload".getBytes(StandardCharsets.UTF_8);
        storageService.store("media/20261206/a.jpg", data, "image/jpeg");
        storageService.store("media/20261206/b.jpg", data, "image/jpeg");

        verify(s3Client, times(1)).headBucket(any(HeadBucketRequest.class));
        verify(s3Client, times(1)).createBucket(any(CreateBucketRequest.class));
        verify(s3Client, times(2)).putObject(any(PutObjectRequest.class), any(RequestBody.class));
    }

    @Test
    void storeToleratesBucketAlreadyOwnedByYouAndRejectsOverwriteOrBadKey() {
        when(s3Client.headBucket(any(HeadBucketRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(404).message("not found").build());
        when(s3Client.createBucket(any(CreateBucketRequest.class)))
                .thenThrow(BucketAlreadyOwnedByYouException.builder().message("owned").build());
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().contentLength(5L).build());

        assertThatThrownBy(() -> storageService.store("media/20261206/dup.jpg", new byte[]{1, 2}, "image/jpeg"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.STATE_CONFLICT);

        verify(s3Client, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));

        for (String badKey : new String[]{null, "  ", "../escape.jpg", "/abs.jpg", "a\\b.jpg", "a\0b.jpg"}) {
            assertThatThrownBy(() -> storageService.store(badKey, new byte[]{1}, "image/jpeg"))
                    .isInstanceOf(BusinessException.class)
                    .extracting(ex -> ((BusinessException) ex).getErrorCode())
                    .isEqualTo(ErrorCode.BAD_REQUEST);
        }
    }

    @Test
    void storeWrapsPutObjectAndBucketFailures() {
        when(s3Client.headBucket(any(HeadBucketRequest.class)))
                .thenThrow(SdkClientException.create("timeout"));

        assertThatThrownBy(() -> storageService.store("media/a.jpg", new byte[]{1}, "image/jpeg"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INTERNAL_ERROR);

        RustFsMediaStorageService fresh = new RustFsMediaStorageService(s3Client, BUCKET);
        when(s3Client.headBucket(any(HeadBucketRequest.class)))
                .thenReturn(HeadBucketResponse.builder().build());
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(404).message("missing").build());
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(SdkClientException.create("reset"));

        assertThatThrownBy(() -> fresh.store("media/a.jpg", new byte[]{1}, "image/jpeg"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INTERNAL_ERROR);
    }

    @Test
    void readAllReadRangeOpenRangeGetSizeAndExistsHandleSuccessAndErrors() throws Exception {
        byte[] content = "0123456789".getBytes(StandardCharsets.UTF_8);
        when(s3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), content));
        assertThat(storageService.readAll("media/f.bin")).isEqualTo(content);

        byte[] slice = "2345".getBytes(StandardCharsets.UTF_8);
        ResponseInputStream<GetObjectResponse> responseStream = new ResponseInputStream<>(
                GetObjectResponse.builder().contentLength(4L).build(),
                AbortableInputStream.create(new ByteArrayInputStream(slice))
        );
        when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(responseStream);

        try (InputStream in = storageService.openRange("media/f.bin", 2, 5)) {
            assertThat(in.readAllBytes()).isEqualTo(slice);
        }
        ArgumentCaptor<GetObjectRequest> captor = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(s3Client).getObject(captor.capture());
        assertThat(captor.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(captor.getValue().key()).isEqualTo("media/f.bin");
        assertThat(captor.getValue().range()).isEqualTo("bytes=2-5");

        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(416).message("range").build());
        assertThatThrownBy(() -> storageService.openRange("media/f.bin", 20, 30))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> storageService.readRange("media/f.bin", -1, 5))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> storageService.openRange("media/f.bin", 8, 4))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);

        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().contentLength(10L).build());
        assertThat(storageService.getSize("media/f.bin")).isEqualTo(10L);
        assertThat(storageService.exists("media/f.bin")).isTrue();

        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("missing").build());
        assertThat(storageService.exists("media/missing.bin")).isFalse();
        assertThatThrownBy(() -> storageService.getSize("media/missing.bin"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);

        when(s3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(404).message("missing").build());
        assertThatThrownBy(() -> storageService.readAll("media/missing.bin"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void deleteQuietlyAndCloseSuppressExceptions() {
        storageService.deleteQuietly(null);
        storageService.deleteQuietly("   ");
        storageService.deleteQuietly("../bad.jpg");
        verify(s3Client, never()).deleteObject(any(DeleteObjectRequest.class));

        when(s3Client.deleteObject(any(DeleteObjectRequest.class)))
                .thenThrow(SdkClientException.create("network"));
        storageService.deleteQuietly("media/tmp.jpg");
        verify(s3Client, times(1)).deleteObject(any(DeleteObjectRequest.class));

        doThrow(new RuntimeException("close error")).when(s3Client).close();
        storageService.close();
        verify(s3Client, times(1)).close();
    }
}
