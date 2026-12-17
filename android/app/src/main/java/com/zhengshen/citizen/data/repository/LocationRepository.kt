package com.zhengshen.citizen.data.repository

import com.zhengshen.citizen.data.local.AppPreferences
import com.zhengshen.citizen.data.local.db.RegionCacheDao
import com.zhengshen.citizen.data.local.db.RegionTreeCacheEntity
import com.zhengshen.citizen.data.remote.NetworkFactory
import com.zhengshen.citizen.data.remote.ZhengshenApiService
import com.zhengshen.citizen.data.remote.dto.AdminRegionLookupResponseDto
import com.zhengshen.citizen.data.remote.dto.AdminRegionNodeDto
import com.zhengshen.citizen.data.remote.dto.LocationSearchResponseDto
import com.zhengshen.citizen.data.remote.dto.ReverseGeocodeResponseDto
import kotlinx.serialization.builtins.ListSerializer

class LocationRepository(
    private val api: ZhengshenApiService,
    private val regionCacheDao: RegionCacheDao,
    private val preferences: AppPreferences,
) {
    private val treeSerializer = ListSerializer(AdminRegionNodeDto.serializer())

    suspend fun reverseGeocode(lng: Double, lat: Double): Result<ReverseGeocodeResponseDto> = runCatching {
        val resp = api.reverseGeocode(lng = lng, lat = lat)
        resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "逆地理编码失败" })
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun searchPois(keyword: String, city: String? = null, limit: Int = 10): Result<LocationSearchResponseDto> = runCatching {
        val resp = api.searchLocationPois(
            keyword = keyword.trim(),
            city = city?.trim()?.takeIf { it.isNotEmpty() },
            limit = limit,
        )
        resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "地点检索失败" })
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun getRegionTree(forceRefresh: Boolean = false): Result<List<AdminRegionNodeDto>> = runCatching {
        val now = System.currentTimeMillis()
        val cached = regionCacheDao.getTreeCache()
        val isFresh = cached != null && (now - cached.cachedAtMs) < REGION_CACHE_TTL_MS
        if (!forceRefresh && isFresh) {
            return@runCatching NetworkFactory.json.decodeFromString(treeSerializer, cached!!.treeJson)
        }
        val remote = runCatching {
            val resp = api.getRegionTree()
            resp.data?.takeIf { resp.code == "OK" }
                ?: throw ApiFailureException(resp.message.ifBlank { "获取行政区划失败" })
        }
        if (remote.isSuccess) {
            val list = remote.getOrThrow()
            val encoded = NetworkFactory.json.encodeToString(treeSerializer, list)
            regionCacheDao.saveTreeCache(
                RegionTreeCacheEntity(
                    cacheKey = "NATIONAL_TREE",
                    treeJson = encoded,
                    cachedAtMs = now,
                ),
            )
            preferences.setRegionCachedAt(now)
            return@runCatching list
        }
        if (cached != null) {
            return@runCatching NetworkFactory.json.decodeFromString(treeSerializer, cached.treeJson)
        }
        throw remote.exceptionOrNull()!!
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun lookupRegion(code: String): Result<AdminRegionLookupResponseDto> = runCatching {
        val resp = api.lookupRegion(code)
        resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "区划编码查询失败" })
    }.recoverCatching { throw it.toReadableApiError() }

    companion object {
        const val REGION_CACHE_TTL_MS: Long = 24L * 60L * 60L * 1000L
    }
}
