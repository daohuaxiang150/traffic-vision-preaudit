package com.zhengshen.citizen.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zhengshen.citizen.data.local.AppPreferences
import com.zhengshen.citizen.data.local.StoredSession
import com.zhengshen.citizen.data.repository.ApiFailureException
import com.zhengshen.citizen.data.repository.AuthRepository
import com.zhengshen.citizen.ui.screens.AuthFormMode
import com.zhengshen.citizen.ui.screens.AuthUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AppSessionState(
    val initialized: Boolean = false,
    val session: StoredSession = StoredSession(),
    val serverOnline: Boolean = true,
    val authForm: AuthUiState = AuthUiState(),
)

class AppSessionViewModel(
    private val preferences: AppPreferences,
    private val authRepository: AuthRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AppSessionState())
    val uiState: StateFlow<AppSessionState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val loaded = preferences.awaitInitialLoad()
            _uiState.update {
                it.copy(
                    initialized = true,
                    session = loaded,
                    authForm = it.authForm.copy(
                        serverBaseUrl = loaded.baseUrl,
                        username = loaded.username.ifBlank { it.authForm.username },
                    ),
                )
            }
            if (loaded.isLoggedIn) {
                refreshMeSilently()
            }
            preferences.sessionFlow.collect { latest ->
                _uiState.update { cur ->
                    cur.copy(
                        session = latest,
                        authForm = cur.authForm.copy(serverBaseUrl = latest.baseUrl),
                    )
                }
            }
        }
    }

    fun onAuthModeChange(mode: AuthFormMode) {
        _uiState.update { it.copy(authForm = it.authForm.copy(mode = mode, errorMessage = null)) }
    }

    fun onUsernameChange(value: String) {
        _uiState.update { it.copy(authForm = it.authForm.copy(username = value, errorMessage = null)) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(authForm = it.authForm.copy(password = value, errorMessage = null)) }
    }

    fun onRealNameChange(value: String) {
        _uiState.update { it.copy(authForm = it.authForm.copy(realName = value, errorMessage = null)) }
    }

    fun onPhoneChange(value: String) {
        _uiState.update { it.copy(authForm = it.authForm.copy(phone = value, errorMessage = null)) }
    }

    fun onToggleServerEditor() {
        _uiState.update {
            it.copy(authForm = it.authForm.copy(showServerEditor = !it.authForm.showServerEditor))
        }
    }

    fun onServerUrlDraftChange(url: String) {
        _uiState.update { it.copy(authForm = it.authForm.copy(serverBaseUrl = url)) }
    }

    fun saveServerUrl(url: String, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            authRepository.updateBaseUrl(url)
            if (_uiState.value.session.isLoggedIn) {
                refreshMeSilently()
            }
            onSaved()
        }
    }

    fun submitAuth() {
        val form = _uiState.value.authForm
        if (form.isSubmitting) return
        if (form.username.trim().length < 3) {
            setAuthError("请输入至少 3 位用户名")
            return
        }
        if (form.mode == AuthFormMode.LOGIN && form.password.length < 6) {
            setAuthError("请输入至少 6 位登录密码")
            return
        }
        if (form.mode == AuthFormMode.REGISTER) {
            if (form.password.length < 8) {
                setAuthError("注册密码长度至少为 8 位")
                return
            }
            if (form.realName.trim().isEmpty()) {
                setAuthError("请输入真实姓名")
                return
            }
        }

        viewModelScope.launch {
            _uiState.update { it.copy(authForm = it.authForm.copy(isSubmitting = true, errorMessage = null)) }
            authRepository.updateBaseUrl(form.serverBaseUrl)
            val result = if (form.mode == AuthFormMode.LOGIN) {
                authRepository.login(form.username, form.password)
            } else {
                authRepository.register(form.username, form.password, form.realName, form.phone)
            }
            result.onSuccess {
                _uiState.update {
                    it.copy(
                        serverOnline = true,
                        authForm = it.authForm.copy(isSubmitting = false, password = "", errorMessage = null),
                    )
                }
            }.onFailure { err ->
                val isNet = (err as? ApiFailureException)?.isNetworkError == true
                _uiState.update {
                    it.copy(
                        serverOnline = !isNet,
                        authForm = it.authForm.copy(
                            isSubmitting = false,
                            errorMessage = err.message ?: "请求失败，请稍后重试",
                        ),
                    )
                }
            }
        }
    }

    fun refreshMeSilently() {
        viewModelScope.launch {
            val result = authRepository.fetchCurrentUser()
            result.onSuccess {
                _uiState.update { it.copy(serverOnline = true) }
            }.onFailure { err ->
                val isNet = (err as? ApiFailureException)?.isNetworkError == true
                if (isNet) {
                    _uiState.update { it.copy(serverOnline = false) }
                }
            }
        }
    }

    fun setAmapPrivacyAccepted(accepted: Boolean) {
        viewModelScope.launch {
            preferences.setAmapPrivacyAccepted(accepted)
        }
    }

    fun logout() {
        viewModelScope.launch {
            authRepository.logout()
            _uiState.update {
                it.copy(
                    authForm = it.authForm.copy(password = "", errorMessage = null, isSubmitting = false),
                )
            }
        }
    }

    private fun setAuthError(msg: String) {
        _uiState.update { it.copy(authForm = it.authForm.copy(errorMessage = msg)) }
    }
}
