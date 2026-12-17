package com.zhengshen.citizen.data.repository

import com.zhengshen.citizen.data.local.AppPreferences
import com.zhengshen.citizen.data.remote.NetworkFactory
import com.zhengshen.citizen.data.remote.ZhengshenApiService
import com.zhengshen.citizen.data.remote.dto.ApiResponseDto
import com.zhengshen.citizen.data.remote.dto.AuthTokenResponseDto
import com.zhengshen.citizen.data.remote.dto.LoginRequestDto
import com.zhengshen.citizen.data.remote.dto.RegisterRequestDto
import com.zhengshen.citizen.data.remote.dto.UserInfoDto
import kotlinx.serialization.json.JsonElement
import retrofit2.HttpException
import java.io.IOException

class ApiFailureException(
    override val message: String,
    val isNetworkError: Boolean = false,
) : Exception(message)

internal fun Throwable.toReadableApiError(): ApiFailureException {
    if (this is ApiFailureException) return this
    if (this is HttpException) {
        val raw = runCatching { response()?.errorBody()?.string() }.getOrNull().orEmpty()
        val parsedMsg = runCatching {
            NetworkFactory.json.decodeFromString(ApiResponseDto.serializer(JsonElement.serializer()), raw).message
        }.getOrNull()?.takeIf { it.isNotBlank() }
        val fallback = when (code()) {
            400 -> "请求参数有误，请检查填写内容"
            401 -> "登录已过期或账号密码错误，请重新登录"
            403 -> "当前账号无权执行该操作"
            404 -> "目标记录不存在"
            else -> "服务请求失败（HTTP ${code()}）"
        }
        return ApiFailureException(parsedMsg ?: fallback, isNetworkError = false)
    }
    if (this is IOException) {
        return ApiFailureException("网络连接不可用，请检查服务器地址或网络状态", isNetworkError = true)
    }
    return ApiFailureException(message ?: "操作未能完成，请稍后重试", isNetworkError = false)
}

class AuthRepository(
    private val api: ZhengshenApiService,
    private val preferences: AppPreferences,
) {
    suspend fun login(username: String, password: String): Result<AuthTokenResponseDto> = runCatching {
        val resp = api.login(LoginRequestDto(username = username.trim(), password = password))
        val payload = resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "登录失败" })
        preferences.saveAuth(
            accessToken = payload.accessToken,
            refreshToken = payload.refreshToken,
            userId = payload.user.id,
            username = payload.user.username,
            realName = payload.user.realName,
            role = payload.user.role,
            badgeNo = payload.user.badgeNo,
        )
        payload
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun register(
        username: String,
        password: String,
        realName: String,
        phone: String?,
    ): Result<AuthTokenResponseDto> = runCatching {
        val resp = api.register(
            RegisterRequestDto(
                username = username.trim(),
                password = password,
                realName = realName.trim(),
                phone = phone?.trim()?.takeIf { it.isNotEmpty() },
            ),
        )
        val payload = resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "注册失败" })
        preferences.saveAuth(
            accessToken = payload.accessToken,
            refreshToken = payload.refreshToken,
            userId = payload.user.id,
            username = payload.user.username,
            realName = payload.user.realName,
            role = payload.user.role,
            badgeNo = payload.user.badgeNo,
        )
        payload
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun fetchCurrentUser(): Result<UserInfoDto> = runCatching {
        val resp = api.me()
        val user = resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "获取用户信息失败" })
        val cur = preferences.currentSession()
        preferences.saveAuth(
            accessToken = cur.accessToken,
            refreshToken = cur.refreshToken,
            userId = user.id,
            username = user.username,
            realName = user.realName,
            role = user.role,
            badgeNo = user.badgeNo,
        )
        user
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun updateBaseUrl(url: String) {
        preferences.updateBaseUrl(url)
    }

    suspend fun logout() {
        preferences.clearAuth()
    }
}
