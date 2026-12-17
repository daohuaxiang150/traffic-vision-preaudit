package com.zhengshen.citizen.data.remote

import com.zhengshen.citizen.data.remote.dto.AdminRegionLookupResponseDto
import com.zhengshen.citizen.data.remote.dto.AdminRegionNodeDto
import com.zhengshen.citizen.data.remote.dto.ApiResponseDto
import com.zhengshen.citizen.data.remote.dto.AuthTokenResponseDto
import com.zhengshen.citizen.data.remote.dto.CitizenPackageDetailDto
import com.zhengshen.citizen.data.remote.dto.CitizenPackageSummaryDto
import com.zhengshen.citizen.data.remote.dto.LocationSearchResponseDto
import com.zhengshen.citizen.data.remote.dto.LoginRequestDto
import com.zhengshen.citizen.data.remote.dto.PackageSubmitResponseDto
import com.zhengshen.citizen.data.remote.dto.PageResultDto
import com.zhengshen.citizen.data.remote.dto.PlateRecognizeResponseDto
import com.zhengshen.citizen.data.remote.dto.PrecheckRequestDto
import com.zhengshen.citizen.data.remote.dto.PrecheckResponseDto
import com.zhengshen.citizen.data.remote.dto.RefreshRequestDto
import com.zhengshen.citizen.data.remote.dto.RegisterRequestDto
import com.zhengshen.citizen.data.remote.dto.ReverseGeocodeResponseDto
import com.zhengshen.citizen.data.remote.dto.UserInfoDto
import okhttp3.MultipartBody
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query

interface ZhengshenApiService {
    @POST("api/v1/auth/login")
    suspend fun login(@Body request: LoginRequestDto): ApiResponseDto<AuthTokenResponseDto>

    @POST("api/v1/auth/register")
    suspend fun register(@Body request: RegisterRequestDto): ApiResponseDto<AuthTokenResponseDto>

    @POST("api/v1/auth/refresh")
    suspend fun refresh(@Body request: RefreshRequestDto): ApiResponseDto<AuthTokenResponseDto>

    @GET("api/v1/auth/me")
    suspend fun me(): ApiResponseDto<UserInfoDto>

    @Multipart
    @POST("api/v1/citizen/packages/recognize-plate")
    suspend fun recognizePlate(
        @Part files: List<MultipartBody.Part>,
    ): ApiResponseDto<PlateRecognizeResponseDto>

    @POST("api/v1/citizen/packages/precheck")
    suspend fun precheck(@Body request: PrecheckRequestDto): ApiResponseDto<PrecheckResponseDto>

    @Multipart
    @POST("api/v1/citizen/packages")
    suspend fun submitPackage(
        @Part parts: List<MultipartBody.Part>,
    ): ApiResponseDto<PackageSubmitResponseDto>

    @GET("api/v1/citizen/packages")
    suspend fun listPackages(
        @Query("page") page: Int = 1,
        @Query("size") size: Int = 20,
        @Query("status") status: String? = null,
        @Query("reportedPlate") reportedPlate: String? = null,
    ): ApiResponseDto<PageResultDto<CitizenPackageSummaryDto>>

    @GET("api/v1/citizen/packages/{id}")
    suspend fun getPackageDetail(@Path("id") id: String): ApiResponseDto<CitizenPackageDetailDto>

    @GET("api/v1/citizen/location/reverse")
    suspend fun reverseGeocode(
        @Query("lng") lng: Double,
        @Query("lat") lat: Double,
    ): ApiResponseDto<ReverseGeocodeResponseDto>

    @GET("api/v1/citizen/location/search")
    suspend fun searchLocationPois(
        @Query("keyword") keyword: String,
        @Query("city") city: String? = null,
        @Query("limit") limit: Int = 10,
    ): ApiResponseDto<LocationSearchResponseDto>

    @GET("api/v1/location/regions/tree")
    suspend fun getRegionTree(): ApiResponseDto<List<AdminRegionNodeDto>>

    @GET("api/v1/location/regions/lookup")
    suspend fun lookupRegion(@Query("code") code: String): ApiResponseDto<AdminRegionLookupResponseDto>
}
