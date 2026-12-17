package com.zhengshen.citizen.data.remote.dto

import kotlinx.serialization.Serializable

@Serializable
data class ApiResponseDto<T>(
    val code: String = "",
    val message: String = "",
    val data: T? = null,
    val traceId: String? = null,
    val timestamp: String? = null,
)

@Serializable
data class PageResultDto<T>(
    val records: List<T> = emptyList(),
    val total: Long = 0L,
    val page: Int = 1,
    val size: Int = 20,
)

@Serializable
data class LoginRequestDto(
    val username: String,
    val password: String,
)

@Serializable
data class RegisterRequestDto(
    val username: String,
    val password: String,
    val realName: String,
    val phone: String? = null,
)

@Serializable
data class RefreshRequestDto(
    val refreshToken: String,
)

@Serializable
data class UserInfoDto(
    val id: String,
    val username: String,
    val realName: String,
    val badgeNo: String? = null,
    val role: String,
)

@Serializable
data class AuthTokenResponseDto(
    val accessToken: String,
    val refreshToken: String,
    val expiresIn: Long,
    val user: UserInfoDto,
)

@Serializable
data class PrecheckMediaItemDto(
    val mediaType: String,
    val fileSizeBytes: Long,
    val mimeType: String,
    val captureTime: String? = null,
    val durationSec: Double? = null,
)

@Serializable
data class PrecheckRequestDto(
    val mediaItems: List<PrecheckMediaItemDto>,
)

@Serializable
data class PrecheckWarningDto(
    val code: String,
    val severity: String,
    val message: String,
)

@Serializable
data class PrecheckResponseDto(
    val passed: Boolean,
    val warnings: List<PrecheckWarningDto> = emptyList(),
)

@Serializable
data class PlateRecognizeBboxDto(
    val x: Double,
    val y: Double,
    val w: Double,
    val h: Double,
)

@Serializable
data class PlateRecognizeCandidateDto(
    val plate: String,
    val confidence: Double,
    val sourceFileIndex: Int,
    val sourceFileName: String,
    val mediaType: String,
    val keyframeIndex: Int? = null,
    val timestampSec: Double? = null,
    val bbox: PlateRecognizeBboxDto? = null,
    val framePreviewBase64: String? = null,
)

@Serializable
data class PlateRecognizeResponseDto(
    val recognized: Boolean,
    val degraded: Boolean,
    val bestPlate: String? = null,
    val bestConfidence: Double = 0.0,
    val candidates: List<PlateRecognizeCandidateDto> = emptyList(),
    val sampledFrameCount: Int = 0,
    val truncated: Boolean = false,
    val message: String = "",
)

@Serializable
data class PackageSubmitResponseDto(
    val packageId: String,
    val packageNo: String,
    val status: String,
    val statusRemark: String? = null,
    val isDuplicate: Boolean = false,
    val duplicateOfId: String? = null,
)

@Serializable
data class CitizenPackageSummaryDto(
    val packageId: String,
    val packageNo: String,
    val reportedPlate: String,
    val detectedPlate: String? = null,
    val locationText: String,
    val districtCode: String? = null,
    val status: String,
    val statusRemark: String? = null,
    val isDuplicate: Boolean = false,
    val duplicateOfId: String? = null,
    val mediaCount: Int = 0,
    val createdAt: String = "",
    val updatedAt: String = "",
)

@Serializable
data class KeyframeItemDto(
    val index: Int,
    val timestampSec: Double,
    val url: String,
)

@Serializable
data class CitizenMediaItemDto(
    val id: String,
    val mediaType: String,
    val originalFilename: String,
    val mimeType: String,
    val fileSize: Long,
    val width: Int? = null,
    val height: Int? = null,
    val durationSec: Double? = null,
    val exifCaptureTime: String? = null,
    val accessUrl: String,
    val keyframes: List<KeyframeItemDto> = emptyList(),
)

@Serializable
data class DefectBboxItemDto(
    val x: Double,
    val y: Double,
    val w: Double,
    val h: Double,
    val label: String,
    val keyframeIndex: Int? = null,
)

@Serializable
data class CitizenDefectItemDto(
    val id: String,
    val mediaId: String? = null,
    val defectCode: String,
    val defectName: String,
    val severity: String,
    val detailMessage: String,
    val bbox: DefectBboxItemDto? = null,
)

@Serializable
data class CitizenPackageDetailDto(
    val packageId: String,
    val packageNo: String,
    val reportedPlate: String,
    val detectedPlate: String? = null,
    val locationText: String,
    val districtCode: String? = null,
    val gpsLng: Double? = null,
    val gpsLat: Double? = null,
    val captureStartTime: String? = null,
    val captureEndTime: String? = null,
    val description: String? = null,
    val status: String,
    val statusRemark: String? = null,
    val isDuplicate: Boolean = false,
    val duplicateOfId: String? = null,
    val returnReason: String? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
    val mediaList: List<CitizenMediaItemDto> = emptyList(),
    val defects: List<CitizenDefectItemDto> = emptyList(),
)

@Serializable
data class ReverseGeocodeResponseDto(
    val locationText: String,
    val districtCode: String,
    val districtName: String,
    val city: String,
    val province: String,
    val source: String,
)

@Serializable
data class LocationSearchItemDto(
    val name: String,
    val address: String,
    val districtCode: String,
    val districtName: String,
    val city: String,
    val province: String,
    val lng: Double,
    val lat: Double,
)

@Serializable
data class LocationSearchResponseDto(
    val items: List<LocationSearchItemDto> = emptyList(),
    val source: String = "FALLBACK",
)

@Serializable
data class AdminRegionNodeDto(
    val code: String,
    val name: String,
    val level: Int,
    val centerLng: Double,
    val centerLat: Double,
    val children: List<AdminRegionNodeDto> = emptyList(),
)

@Serializable
data class AdminRegionLookupResponseDto(
    val code: String,
    val name: String,
    val parentCode: String? = null,
    val level: Int,
    val fullName: String,
    val province: String,
    val city: String,
    val district: String,
    val pathCodes: List<String> = emptyList(),
    val pathNames: List<String> = emptyList(),
    val centerLng: Double,
    val centerLat: Double,
)
