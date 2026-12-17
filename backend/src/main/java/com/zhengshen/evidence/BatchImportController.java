package com.zhengshen.evidence;

import com.zhengshen.common.api.ApiResponse;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.evidence.dto.BatchImportResponse;
import com.zhengshen.security.AuthenticatedUser;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;

@RestController
@RequestMapping("/api/v1/officer/packages")
public class BatchImportController {

    private final BatchImportService batchImportService;

    public BatchImportController(BatchImportService batchImportService) {
        this.batchImportService = batchImportService;
    }

    @PostMapping(value = "/batch-import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('OFFICER', 'ADMIN')")
    public ApiResponse<BatchImportResponse> batchImport(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请上传非空的 ZIP 压缩包");
        }
        if (file.getSize() > BatchImportService.MAX_ZIP_BYTES) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "单个 ZIP 压缩包不能超过 50MB");
        }
        try (InputStream inputStream = file.getInputStream()) {
            return ApiResponse.ok(batchImportService.importZip(inputStream, file.getSize(), currentUser.id()));
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "读取 ZIP 文件失败");
        }
    }
}
