package com.bilimuse.app

import com.bilimuse.app.data.update.GitHubUpdater
import com.bilimuse.app.data.update.UpdateCheckResult
import com.bilimuse.app.data.update.UpdateStatus
import com.bilimuse.app.data.update.UpdateUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 应用自动更新控制器：封装检查、下载与 APK 校验的状态流与协程任务。
 */
internal class UpdateController(
    private val updater: GitHubUpdater,
    private val scope: CoroutineScope,
    private val onMessage: (String) -> Unit,
) {
    private val _update = MutableStateFlow(UpdateUiState())
    val update: StateFlow<UpdateUiState> = _update.asStateFlow()
    val autoCheckUpdates: StateFlow<Boolean> = updater.autoCheckEnabled

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var checkedThisSession = false

    fun checkForUpdates() {
        if (checkJob?.isActive == true || downloadJob?.isActive == true) return
        checkedThisSession = true
        checkJob = scope.launch {
            _update.update { it.copy(status = UpdateStatus.CHECKING, error = null) }
            try {
                when (val result = updater.check()) {
                    is UpdateCheckResult.Available -> {
                        _update.value = UpdateUiState(
                            status = UpdateStatus.AVAILABLE,
                            update = result.update,
                            totalBytes = result.update.asset.size,
                        )
                        onMessage("发现新版本 v${result.update.version}")
                    }
                    UpdateCheckResult.UpToDate -> {
                        _update.value = UpdateUiState(status = UpdateStatus.UP_TO_DATE)
                        onMessage("已是最新版本 v${BuildConfig.VERSION_NAME}")
                    }
                    UpdateCheckResult.NoRelease -> {
                        _update.value = UpdateUiState(status = UpdateStatus.NO_RELEASE)
                        onMessage("GitHub 上还没有已发布的版本")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _update.update {
                    it.copy(status = UpdateStatus.FAILED, error = e.message ?: "检查更新失败")
                }
                onMessage(e.message ?: "检查更新失败")
            }
        }
    }

    fun downloadUpdate() {
        val update = _update.value.update ?: return
        if (downloadJob?.isActive == true) return
        checkJob?.cancel()
        downloadJob = scope.launch {
            val self = coroutineContext[Job]
            _update.update {
                it.copy(
                    status = UpdateStatus.DOWNLOADING,
                    downloadedBytes = 0L,
                    totalBytes = update.asset.size,
                    apkFile = null,
                    error = null,
                )
            }
            try {
                val file = updater.download(update) { downloaded, total ->
                    if (_update.value.status == UpdateStatus.DOWNLOADING) {
                        _update.update {
                            it.copy(downloadedBytes = downloaded, totalBytes = total)
                        }
                    }
                }
                val problem = withContext(Dispatchers.IO) { updater.validateApk(file, update) }
                if (problem != null) {
                    file.delete()
                    throw IllegalStateException(problem)
                }
                _update.update {
                    it.copy(
                        status = UpdateStatus.READY,
                        downloadedBytes = file.length(),
                        totalBytes = file.length(),
                        apkFile = file,
                        error = null,
                    )
                }
                onMessage("更新包已下载并通过校验，点击安装")
            } catch (e: CancellationException) {
                if (downloadJob === self) {
                    _update.update {
                        it.copy(
                            status = UpdateStatus.AVAILABLE,
                            downloadedBytes = 0L,
                            totalBytes = update.asset.size,
                            apkFile = null,
                            error = null,
                        )
                    }
                }
                throw e
            } catch (e: Exception) {
                if (downloadJob === self) {
                    _update.update {
                        it.copy(
                            status = UpdateStatus.FAILED,
                            apkFile = null,
                            error = e.message ?: "下载更新失败",
                        )
                    }
                    onMessage(e.message ?: "下载更新失败")
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    fun setAutoCheckEnabled(enabled: Boolean) {
        updater.setAutoCheckEnabled(enabled)
    }

    suspend fun autoCheckOnStartup() {
        if (checkedThisSession || !updater.shouldAutoCheck()) return
        checkedThisSession = true
        try {
            when (val result = updater.check()) {
                is UpdateCheckResult.Available -> {
                    _update.value = UpdateUiState(
                        status = UpdateStatus.AVAILABLE,
                        update = result.update,
                        totalBytes = result.update.asset.size,
                    )
                    onMessage("发现新版本 v${result.update.version}，可在设置中更新")
                }
                UpdateCheckResult.NoRelease, UpdateCheckResult.UpToDate -> Unit
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 启动时的自动检查失败不打扰用户；设置页仍可手动重试。
        }
    }
}
