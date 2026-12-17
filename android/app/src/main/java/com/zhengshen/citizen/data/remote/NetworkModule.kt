package com.zhengshen.citizen.data.remote

import com.zhengshen.citizen.data.local.AppPreferences
import com.zhengshen.citizen.data.remote.dto.ApiResponseDto
import com.zhengshen.citizen.data.remote.dto.AuthTokenResponseDto
import com.zhengshen.citizen.data.remote.dto.RefreshRequestDto
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Authenticator
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import okio.BufferedSink
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.TimeUnit

class DynamicBaseUrlInterceptor(
    private val baseUrlProvider: () -> String,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val configured = baseUrlProvider().toHttpUrlOrNull() ?: return chain.proceed(original)
        val newUrl = original.url.newBuilder()
            .scheme(configured.scheme)
            .host(configured.host)
            .port(configured.port)
            .build()
        return chain.proceed(original.newBuilder().url(newUrl).build())
    }
}

class AuthTokenInterceptor(
    private val accessTokenProvider: () -> String,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val path = req.url.encodedPath
        if (path.endsWith("/auth/login") || path.endsWith("/auth/register") || path.endsWith("/auth/refresh")) {
            return chain.proceed(req)
        }
        val token = accessTokenProvider().trim()
        if (token.isEmpty()) return chain.proceed(req)
        return chain.proceed(
            req.newBuilder()
                .header("Authorization", "Bearer $token")
                .build(),
        )
    }
}

class TokenRefreshAuthenticator(
    private val preferences: AppPreferences,
    private val refreshClient: OkHttpClient,
    private val json: Json,
) : Authenticator {
    private val lock = Any()

    override fun authenticate(route: Route?, response: Response): Request? {
        if (responseCount(response) >= 2) return null
        val path = response.request.url.encodedPath
        if (path.endsWith("/auth/login") || path.endsWith("/auth/register") || path.endsWith("/auth/refresh")) {
            return null
        }

        synchronized(lock) {
            val current = preferences.currentSession()
            val reqAuth = response.request.header("Authorization")
            if (current.accessToken.isNotBlank() && reqAuth != "Bearer ${current.accessToken}") {
                return response.request.newBuilder()
                    .header("Authorization", "Bearer ${current.accessToken}")
                    .build()
            }

            val refreshToken = current.refreshToken.trim()
            if (refreshToken.isEmpty()) {
                runBlocking { preferences.clearAuth() }
                return null
            }

            val baseUrl = current.baseUrl.trimEnd('/')
            val bodyJson = json.encodeToString(RefreshRequestDto.serializer(), RefreshRequestDto(refreshToken))
            val refreshReq = Request.Builder()
                .url("$baseUrl/api/v1/auth/refresh")
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val refreshed = runCatching {
                refreshClient.newCall(refreshReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string().orEmpty()
                    val parsed = json.decodeFromString(
                        ApiResponseDto.serializer(AuthTokenResponseDto.serializer()),
                        raw,
                    )
                    if (parsed.code == "OK") parsed.data else null
                }
            }.getOrNull()

            if (refreshed == null) {
                runBlocking { preferences.clearAuth() }
                return null
            }

            runBlocking {
                preferences.saveAuth(
                    accessToken = refreshed.accessToken,
                    refreshToken = refreshed.refreshToken,
                    userId = refreshed.user.id,
                    username = refreshed.user.username,
                    realName = refreshed.user.realName,
                    role = refreshed.user.role,
                    badgeNo = refreshed.user.badgeNo,
                )
            }

            return response.request.newBuilder()
                .header("Authorization", "Bearer ${refreshed.accessToken}")
                .build()
        }
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}

class ProgressRequestBody(
    private val file: File,
    private val mediaType: MediaType,
    private val onBytesWritten: (Long) -> Unit,
) : RequestBody() {
    override fun contentType(): MediaType = mediaType

    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
        val buffer = ByteArray(16 * 1024)
        FileInputStream(file).use { input ->
            var read = input.read(buffer)
            while (read != -1) {
                sink.write(buffer, 0, read)
                onBytesWritten(read.toLong())
                read = input.read(buffer)
            }
        }
    }
}

object NetworkFactory {
    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
    }

    fun createBareClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    fun createApiClient(
        preferences: AppPreferences,
        bareClient: OkHttpClient,
    ): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .addInterceptor(DynamicBaseUrlInterceptor { preferences.currentSession().baseUrl })
        .addInterceptor(AuthTokenInterceptor { preferences.currentSession().accessToken })
        .authenticator(TokenRefreshAuthenticator(preferences, bareClient, json))
        .build()

    fun createMediaClient(preferences: AppPreferences): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .addInterceptor(AuthTokenInterceptor { preferences.currentSession().accessToken })
        .build()

    fun createApiService(
        client: OkHttpClient,
        baseUrl: String = "http://127.0.0.1:8080/",
    ): ZhengshenApiService {
        val safeUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        return Retrofit.Builder()
            .baseUrl(safeUrl)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ZhengshenApiService::class.java)
    }

    fun resolveMediaUrl(baseUrl: String, accessUrl: String): String {
        if (accessUrl.startsWith("http://") || accessUrl.startsWith("https://")) {
            return accessUrl
        }
        val cleanBase = baseUrl.trimEnd('/')
        val cleanPath = if (accessUrl.startsWith("/")) accessUrl else "/$accessUrl"
        return "$cleanBase$cleanPath"
    }
}
