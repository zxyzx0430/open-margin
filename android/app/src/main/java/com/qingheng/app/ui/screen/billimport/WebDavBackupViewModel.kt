package com.qingheng.app.ui.screen.billimport

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qingheng.app.backup.AndroidBackupStorage
import com.qingheng.app.backup.BackupPreview
import com.qingheng.app.backup.BackupRestoreOptions
import com.qingheng.app.backup.BackupRestoreResult
import com.qingheng.app.backup.webdav.WebDavBackupCoordinator
import com.qingheng.app.backup.webdav.WebDavBackupFile
import com.qingheng.app.backup.webdav.WebDavBackupWorker
import com.qingheng.app.backup.webdav.WebDavConfig
import com.qingheng.app.backup.webdav.WebDavPrefs
import com.qingheng.app.backup.webdav.WebDavPreset
import com.qingheng.app.backup.webdav.WebDavSecretException
import com.qingheng.app.i18n.tr
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class WebDavBackupViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    storage: AndroidBackupStorage,
) : ViewModel() {

    private val prefs = WebDavPrefs(context)
    private val coordinator = WebDavBackupCoordinator(
        context = context,
        storage = storage,
        prefs = prefs,
    )

    data class UiState(
        val preset: WebDavPreset = WebDavPreset.JIANGUOYUN,
        val serverUrl: String = WebDavPreset.JIANGUOYUN.defaultUrl,
        val username: String = "",
        val password: String = "",
        val autoEnabled: Boolean = false,
        val wifiOnly: Boolean = false,
        val lastBackupMs: Long = 0L,
        val lastBackupStatus: String = "",
        /** 最近一次自动备份失败（含从未成功过的首次失败）。 */
        val lastBackupFailed: Boolean = false,
        val lastBackupFailureMs: Long = 0L,
        val testing: Boolean = false,
        val backingUp: Boolean = false,
        val loadingRemote: Boolean = false,
        val restoring: Boolean = false,
        val remoteFiles: List<WebDavBackupFile> = emptyList(),
        val selectedFile: WebDavBackupFile? = null,
        val pendingZipBytes: ByteArray? = null,
        val preview: BackupPreview? = null,
        val restoreResult: BackupRestoreResult? = null,
        val feedback: String? = null,
        val error: String? = null,
        /** 加密失败时贴在密码输入框下方的错误，确保用户不用滚动就能看到。 */
        val passwordError: String? = null,
        /** 用户本次打开界面后是否动过密码框。 */
        val passwordEdited: Boolean = false,
        /** 本地有密文但解不开；此时密码框为空，保存时不能把旧密文覆盖掉。 */
        val passwordDecryptFailed: Boolean = false,
    ) {
        val isBusy: Boolean get() = testing || backingUp || loadingRemote || restoring
    }

    private val _state = MutableStateFlow(loadInitial())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private fun loadInitial(): UiState {
        val snap = prefs.read()
        return UiState(
            preset = snap.preset,
            serverUrl = snap.serverUrl,
            username = snap.username,
            password = snap.password,
            autoEnabled = snap.autoEnabled,
            wifiOnly = snap.wifiOnly,
            lastBackupMs = snap.lastBackupMs,
            lastBackupStatus = snap.lastBackupStatus,
            lastBackupFailed = snap.lastBackupFailed,
            lastBackupFailureMs = snap.lastBackupFailureMs,
            passwordDecryptFailed = snap.passwordDecryptFailed,
        )
    }

    fun refreshFromPrefs() {
        val snap = prefs.read()
        _state.update {
            it.copy(
                lastBackupMs = snap.lastBackupMs,
                lastBackupStatus = snap.lastBackupStatus,
                lastBackupFailed = snap.lastBackupFailed,
                lastBackupFailureMs = snap.lastBackupFailureMs,
            )
        }
    }

    fun selectPreset(preset: WebDavPreset) {
        _state.update {
            it.copy(
                preset = preset,
                serverUrl = preset.defaultUrl,
                feedback = null,
                error = null,
            )
        }
    }

    fun updateUrl(value: String) {
        _state.update { it.copy(serverUrl = value, feedback = null, error = null) }
    }

    fun updateUsername(value: String) {
        _state.update { it.copy(username = value, feedback = null, error = null) }
    }

    fun updatePassword(value: String) {
        _state.update {
            it.copy(
                password = value,
                passwordEdited = true,
                passwordDecryptFailed = false,
                passwordError = null,
                feedback = null,
                error = null,
            )
        }
    }

    fun setAutoEnabled(enabled: Boolean) {
        val next = _state.value.copy(autoEnabled = enabled)
        if (!saveConfigInternal(next)) return
        _state.update { it.copy(autoEnabled = enabled) }
    }

    fun setWifiOnly(wifiOnly: Boolean) {
        val next = _state.value.copy(wifiOnly = wifiOnly)
        if (!saveConfigInternal(next)) return
        _state.update { it.copy(wifiOnly = wifiOnly) }
    }

    /**
     * 保存配置。[config] 用于开关这类「先改字段再保存」的调用：保存失败时界面保持原状。
     * @return false 表示加密失败，错误已写入 [UiState.passwordError]，调用方不得继续后续动作。
     */
    fun saveConfigInternal(config: UiState = _state.value): Boolean {
        val passwordArg = if (config.passwordDecryptFailed && !config.passwordEdited) {
            // 旧密文解不开只是暂时性故障（如 Keystore 密钥暂不可用），不要用空串覆盖。
            null
        } else {
            config.password
        }
        return try {
            prefs.saveConfig(
                preset = config.preset,
                serverUrl = config.serverUrl,
                username = config.username,
                password = passwordArg,
                autoEnabled = config.autoEnabled,
                wifiOnly = config.wifiOnly,
            )
            WebDavBackupWorker.syncSchedule(
                context = context,
                enabled = config.autoEnabled && config.serverUrl.startsWith("http") &&
                    config.username.isNotBlank() &&
                    // 密文保留（解不开）时仍保持调度：Keystore 恢复后 worker 可自行继续。
                    (config.password.isNotBlank() || passwordArg == null),
                wifiOnly = config.wifiOnly,
            )
            if (_state.value.passwordError != null) {
                _state.update { it.copy(passwordError = null) }
            }
            true
        } catch (_: WebDavSecretException) {
            _state.update {
                it.copy(
                    error = null,
                    passwordError = tr("应用密码加密失败，配置未保存，请重试"),
                )
            }
            false
        }
    }

    fun testConnection() {
        val cur = _state.value
        if (cur.isBusy) return
        if (!saveConfigInternal()) return
        _state.update { it.copy(testing = true, feedback = null, error = null) }
        viewModelScope.launch {
            val res = runCatching {
                withContext(Dispatchers.IO) {
                    coordinator.testConnection(WebDavConfig(cur.serverUrl, cur.username, cur.password))
                }
            }
            res.fold(
                onSuccess = { count ->
                    _state.update {
                        it.copy(
                            testing = false,
                            feedback = "连接成功，网盘里已有 $count 份清衡备份",
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(testing = false, error = err.message ?: "连接失败")
                    }
                },
            )
        }
    }

    fun backupNow() {
        val cur = _state.value
        if (cur.isBusy) return
        if (!saveConfigInternal()) return
        _state.update { it.copy(backingUp = true, feedback = null, error = null) }
        viewModelScope.launch {
            val res = runCatching {
                withContext(Dispatchers.IO) {
                    coordinator.backupNow(WebDavConfig(cur.serverUrl, cur.username, cur.password))
                }
            }
            res.fold(
                onSuccess = { manifest ->
                    val snap = prefs.read()
                    _state.update {
                        it.copy(
                            backingUp = false,
                            lastBackupMs = snap.lastBackupMs,
                            lastBackupStatus = snap.lastBackupStatus,
                            lastBackupFailed = snap.lastBackupFailed,
                            lastBackupFailureMs = snap.lastBackupFailureMs,
                            feedback = "备份成功（${manifest.transactionCount} 笔账单 · 自动保留最近 10 份）",
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(backingUp = false, error = err.message ?: "备份失败")
                    }
                },
            )
        }
    }

    fun loadRemoteBackups() {
        val cur = _state.value
        if (cur.isBusy) return
        if (!saveConfigInternal()) return
        _state.update { it.copy(loadingRemote = true, feedback = null, error = null) }
        viewModelScope.launch {
            val res = runCatching {
                withContext(Dispatchers.IO) { coordinator.listRemoteBackups() }
            }
            res.fold(
                onSuccess = { files ->
                    _state.update {
                        it.copy(
                            loadingRemote = false,
                            remoteFiles = files,
                            feedback = if (files.isEmpty()) "网盘目录里还没有备份文件" else null,
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(loadingRemote = false, error = err.message ?: "获取备份列表失败")
                    }
                },
            )
        }
    }

    fun inspectRemoteFile(file: WebDavBackupFile) {
        val cur = _state.value
        if (cur.isBusy) return
        _state.update {
            it.copy(
                loadingRemote = true,
                selectedFile = file,
                preview = null,
                pendingZipBytes = null,
                restoreResult = null,
                error = null,
            )
        }
        viewModelScope.launch {
            val res = runCatching {
                withContext(Dispatchers.IO) { coordinator.downloadAndInspect(file) }
            }
            res.fold(
                onSuccess = { (bytes, preview) ->
                    _state.update {
                        it.copy(
                            loadingRemote = false,
                            pendingZipBytes = bytes,
                            preview = preview,
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        it.copy(
                            loadingRemote = false,
                            selectedFile = null,
                            error = err.message ?: "读取备份预览失败",
                        )
                    }
                },
            )
        }
    }

    fun confirmRestore(overwriteConfigs: Boolean) {
        val cur = _state.value
        val bytes = cur.pendingZipBytes ?: return
        if (cur.isBusy) return
        _state.update { it.copy(restoring = true, error = null) }
        viewModelScope.launch {
            val res = runCatching {
                withContext(Dispatchers.IO) {
                    coordinator.restoreFromBytes(
                        zipBytes = bytes,
                        options = BackupRestoreOptions(
                            restoreEvidence = false,
                            overwriteExistingConfigs = overwriteConfigs,
                        ),
                    )
                }
            }
            res.fold(
                onSuccess = { result ->
                    _state.update {
                        it.copy(
                            restoring = false,
                            pendingZipBytes = null,
                            preview = null,
                            selectedFile = null,
                            restoreResult = result,
                            feedback = "恢复完成：新增 ${result.insertedTransactions} 笔账单 · 跳过 ${result.skippedDuplicateTransactions} 笔重复",
                        )
                    }
                },
                onFailure = { err ->
                    _state.update {
                        // 兜底快照失败会在这里中止覆盖：错误必须留在预览弹窗里可见，
                        // 而不是只写进日志。
                        it.copy(restoring = false, error = tr(err.message ?: "恢复失败"))
                    }
                },
            )
        }
    }

    fun dismissPreview() {
        _state.update {
            it.copy(selectedFile = null, pendingZipBytes = null, preview = null)
        }
    }
}
