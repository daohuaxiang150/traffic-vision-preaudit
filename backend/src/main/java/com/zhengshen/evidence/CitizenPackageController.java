package com.zhengshen.evidence;

import com.zhengshen.common.api.ApiResponse;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.api.PageResult;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.evidence.dto.CitizenPackageDtos.CitizenPackageDetail;
import com.zhengshen.evidence.dto.CitizenPackageDtos.CitizenPackageSummary;
import com.zhengshen.evidence.dto.PackageSubmitResponse;
import com.zhengshen.evidence.dto.PlateRecognizeDtos.PlateRecognizeResponse;
import com.zhengshen.evidence.dto.PrecheckRequest;
import com.zhengshen.evidence.dto.PrecheckResponse;
import com.zhengshen.security.AuthenticatedUser;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@RestController
@RequestMapping("/api/v1/citizen/packages")
public class CitizenPackageController {

    private final EvidenceIngestionService evidenceIngestionService;
    private final PlatePreviewRecognitionService platePreviewRecognitionService;

    public CitizenPackageController(
            EvidenceIngestionService evidenceIngestionService,
            PlatePreviewRecognitionService platePreviewRecognitionService
    ) {
        this.evidenceIngestionService = evidenceIngestionService;
        this.platePreviewRecognitionService = platePreviewRecognitionService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<PackageSubmitResponse> submitPackage(
            @RequestPart(value = "files", required = false) List<MultipartFile> files,
            @RequestParam("reportedPlate") String reportedPlate,
            @RequestParam("locationText") String locationText,
            @RequestParam(value = "districtCode", required = false) String districtCode,
            @RequestParam(value = "gpsLng", required = false) BigDecimal gpsLng,
            @RequestParam(value = "gpsLat", required = false) BigDecimal gpsLat,
            @RequestParam(value = "description", required = false) String description,
            @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        if (files == null || files.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请至少上传 1 个媒体文件");
        }
        List<EvidenceIngestionService.RawMediaUpload> uploads = new ArrayList<>(files.size());
        for (MultipartFile file : files) {
            try {
                uploads.add(new EvidenceIngestionService.RawMediaUpload(
                        file.getOriginalFilename(),
                        file.getBytes(),
                        null
                ));
            } catch (IOException ex) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "读取上传文件失败");
            }
        }
        PackageSubmitResponse response = evidenceIngestionService.ingestPackage(
                currentUser.id(),
                reportedPlate,
                locationText,
                districtCode,
                gpsLng,
                gpsLat,
                description,
                uploads
        );
        return ApiResponse.ok(response);
    }

    @PostMapping("/precheck")
    public ApiResponse<PrecheckResponse> precheck(@Valid @RequestBody PrecheckRequest request) {
        return ApiResponse.ok(evidenceIngestionService.precheck(request));
    }

    @PostMapping(value = "/recognize-plate", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<PlateRecognizeResponse> recognizePlate(
            @RequestPart(value = "files", required = false) List<MultipartFile> files
    ) {
        if (files == null || files.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请至少选择 1 个照片或短视频文件");
        }
        List<EvidenceIngestionService.RawMediaUpload> uploads = new ArrayList<>(files.size());
        for (MultipartFile file : files) {
            try {
                uploads.add(new EvidenceIngestionService.RawMediaUpload(
                        file.getOriginalFilename(),
                        file.getBytes(),
                        null
                ));
            } catch (IOException ex) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "读取上传文件失败");
            }
        }
        return ApiResponse.ok(platePreviewRecognitionService.recognizePlates(uploads));
    }

    @GetMapping
    public ApiResponse<PageResult<CitizenPackageSummary>> listPackages(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) PackageStatus status,
            @RequestParam(required = false) String reportedPlate,
            @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return ApiResponse.ok(evidenceIngestionService.listCitizenPackages(
                currentUser.id(),
                page,
                size,
                status,
                reportedPlate
        ));
    }

    @GetMapping("/{id}")
    public ApiResponse<CitizenPackageDetail> getPackageDetail(
            @PathVariable Long id,
            @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return ApiResponse.ok(evidenceIngestionService.getCitizenPackageDetail(id, currentUser));
    }
}
