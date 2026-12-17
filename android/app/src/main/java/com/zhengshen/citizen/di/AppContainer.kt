package com.zhengshen.citizen.di

import android.content.Context
import coil3.ImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.video.VideoFrameDecoder
import com.zhengshen.citizen.core.media.EvidenceMediaStore
import com.zhengshen.citizen.data.local.AppPreferences
import com.zhengshen.citizen.data.local.db.CitizenDatabase
import com.zhengshen.citizen.data.remote.NetworkFactory
import com.zhengshen.citizen.data.remote.ZhengshenApiService
import com.zhengshen.citizen.data.repository.AuthRepository
import com.zhengshen.citizen.data.repository.EvidenceRepository
import com.zhengshen.citizen.data.repository.LocationRepository
import okhttp3.OkHttpClient

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val preferences = AppPreferences(appContext)
    val database = CitizenDatabase.build(appContext)
    val mediaStore = EvidenceMediaStore(appContext)

    private val bareClient: OkHttpClient = NetworkFactory.createBareClient()
    val apiClient: OkHttpClient = NetworkFactory.createApiClient(preferences, bareClient)
    val mediaClient: OkHttpClient = NetworkFactory.createMediaClient(preferences)

    val apiService: ZhengshenApiService = NetworkFactory.createApiService(apiClient)

    val authRepository = AuthRepository(apiService, preferences)
    val locationRepository = LocationRepository(apiService, database.regionCacheDao(), preferences)
    val evidenceRepository = EvidenceRepository(appContext, apiService, database.draftDao())

    val imageLoader: ImageLoader = ImageLoader.Builder(appContext)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { mediaClient }))
            add(VideoFrameDecoder.Factory())
        }
        .build()
}
