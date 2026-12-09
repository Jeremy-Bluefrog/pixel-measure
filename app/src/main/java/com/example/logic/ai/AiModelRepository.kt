package com.example.logic.ai

import android.content.Context
import android.os.StatFs
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil

/**
 * Manages remote `models_manifest.json` retrieval, manual-only update signaling (`hasUpdate`),
 * storage capacity checks (`StatFs`), HTTP `Range` resumable `.part` downloads with retry/cleanup,
 * SHA-256 verification, and automatic fallback to `AiEngineMode.GEOMETRIC_FALLBACK` on failure.
 */
class AiModelRepository(
    private val modelsRootDir: File,
    private val currentAppVersionCode: Int,
    private val availableBytesProvider: () -> Long,
    callFactory: Call.Factory? = null,
    initialManifestUrl: String = DEFAULT_MANIFEST_URL,
    private val allowCleartextForTests: Boolean = false,
    private val retryBackoffMs: LongArray = DEFAULT_RETRY_BACKOFF_MS,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val ioDispatcher: CoroutineContext = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val autoLoadInInit: Boolean = true
) {
    private val resolvedCallFactory: Call.Factory by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        callFactory ?: defaultOkHttpClient()
    }
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val manifestCacheFile = File(modelsRootDir, "manifest_cache.json")
    private val installedRegistryFile = File(modelsRootDir, "installed_models.json")
    private val stateMutex = Mutex()
    private val activeDownloadJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()

    private var cachedManifest: ModelsManifest? = null
    private var installedRegistry: InstalledModelsRegistry = InstalledModelsRegistry()
    @Volatile
    private var manifestUrl: String = initialManifestUrl
    @Volatile
    private var isLoaded: Boolean = false

    private val _state = MutableStateFlow(AiModelRepositoryState(manifestUrl = initialManifestUrl))
    val state: StateFlow<AiModelRepositoryState> = _state.asStateFlow()

    init {
        if (autoLoadInInit) {
            loadFromDiskLocked(initialManifestUrl)
            isLoaded = true
        }
    }

    private fun loadFromDiskLocked(fallbackManifestUrl: String) {
        modelsRootDir.mkdirs()
        installedRegistry = loadRegistryFromDisk()
        manifestUrl = installedRegistry.manifestUrl
            ?.takeIf { it.isNotBlank() }
            ?: fallbackManifestUrl
        cachedManifest = loadManifestCacheFromDisk()
        pruneMissingInstalledFiles()
        rebuildStateLocked()
    }

    suspend fun ensureLoaded() {
        if (isLoaded) return
        val fallbackUrl = manifestUrl
        withContext(ioDispatcher) {
            stateMutex.withLock {
                if (!isLoaded) {
                    loadFromDiskLocked(fallbackUrl)
                    isLoaded = true
                }
            }
        }
    }

    fun getManifestUrl(): String = manifestUrl

    suspend fun setManifestUrl(newUrl: String): Result<String> = withContext(ioDispatcher) {
        ensureLoaded()
        val trimmed = newUrl.trim()
        val validationError = validateRemoteUrl(trimmed, checkDisallowedExtensions = false)
        if (validationError != null) {
            return@withContext Result.failure(validationError)
        }
        stateMutex.withLock {
            modelsRootDir.mkdirs()
            manifestUrl = trimmed
            installedRegistry = installedRegistry.copy(manifestUrl = trimmed)
            persistRegistryToDisk()
            rebuildStateLocked()
        }
        Result.success(trimmed)
    }

    /**
     * Fetches and caches remote `models_manifest.json`.
     * Updates `hasUpdate` badge state WITHOUT modifying or overwriting active installed model files.
     */
    suspend fun refreshManifest(): Result<ModelsManifest> = withContext(ioDispatcher) {
        ensureLoaded()
        val targetUrl = manifestUrl
        validateRemoteUrl(targetUrl, checkDisallowedExtensions = false)?.let { err ->
            stateMutex.withLock {
                _state.update {
                    it.copy(isRefreshingManifest = false, lastManifestError = err.message)
                }
            }
            return@withContext Result.failure(err)
        }

        stateMutex.withLock {
            _state.update { it.copy(isRefreshingManifest = true, lastManifestError = null) }
        }

        val request = Request.Builder()
            .url(targetUrl)
            .get()
            .build()

        var lastException: Exception? = null
        val maxAttempts = 1 + retryBackoffMs.size
        for (attempt in 1..maxAttempts) {
            currentCoroutineContext().ensureActive()
            try {
                val call = resolvedCallFactory.newCall(request)
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code} fetching manifest")
                    }
                    val bodyText = response.body?.string()
                        ?: throw IOException("Empty manifest body")
                    val parsed = try {
                        json.decodeFromString(ModelsManifest.serializer(), bodyText)
                    } catch (e: Exception) {
                        throw ModelRepositoryException(
                            ModelErrorCode.MANIFEST_PARSE_FAILED,
                            "無法解析遠端模型清單格式：${e.message}",
                            e
                        )
                    }

                    stateMutex.withLock {
                        cachedManifest = parsed
                        persistManifestCacheToDisk(parsed)
                        _state.update {
                            it.copy(
                                isRefreshingManifest = false,
                                lastManifestError = null
                            )
                        }
                        rebuildStateLocked()
                    }
                    return@withContext Result.success(parsed)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: ModelRepositoryException) {
                lastException = e
                break
            } catch (e: Exception) {
                lastException = e
                if (attempt < maxAttempts) {
                    delayFn(retryBackoffMs[attempt - 1])
                }
            }
        }

        val wrapped = (lastException as? ModelRepositoryException)
            ?: ModelRepositoryException(
                ModelErrorCode.MANIFEST_FETCH_FAILED,
                "無法連線取得模型清單：${lastException?.message ?: "未知網路錯誤"}",
                lastException
            )
        stateMutex.withLock {
            _state.update {
                it.copy(isRefreshingManifest = false, lastManifestError = wrapped.message)
            }
        }
        Result.failure(wrapped)
    }

    /**
     * Downloads or manually updates a model identified by [modelId].
     * Enforces:
     * 1. `min_app_version` compatibility check
     * 2. `StatFs` capacity gate (`>= size_bytes * 1.2 + 50 MB`) before network I/O
     * 3. Resumable HTTP `Range` transfer into `<model_id>.onnx.part` with up to 3 retries
     * 4. Automatic `.part` cleanup on cancel or retry exhaustion
     * 5. `size_bytes` and SHA-256 verification; on mismatch deletes file and triggers `GEOMETRIC_FALLBACK`
     */
    suspend fun downloadOrUpdateModel(modelId: String): Result<InstalledModelRecord> =
        withContext(ioDispatcher) {
            ensureLoaded()
            modelsRootDir.mkdirs()
            val safeId = sanitizeModelId(modelId)
                ?: return@withContext Result.failure(
                    ModelRepositoryException(
                        ModelErrorCode.MODEL_NOT_FOUND,
                        "無效的模型識別碼：$modelId"
                    )
                )

            val entry = stateMutex.withLock {
                cachedManifest?.models?.firstOrNull { it.modelId == safeId }
            } ?: return@withContext Result.failure(
                ModelRepositoryException(
                    ModelErrorCode.MODEL_NOT_FOUND,
                    "找不到遠端模型項目：$safeId，請先更新模型清單。"
                )
            )

            validateRemoteUrl(entry.downloadUrl, checkDisallowedExtensions = true)?.let { err ->
                publishModelError(safeId, err, canRetry = false)
                return@withContext Result.failure(err)
            }

            if (entry.minAppVersion > currentAppVersionCode) {
                val err = ModelRepositoryException(
                    ModelErrorCode.INCOMPATIBLE_APP_VERSION,
                    "此模型需要應用程式版本 ${entry.minAppVersion} 以上（目前版本：$currentAppVersionCode）。"
                )
                publishModelError(safeId, err, canRetry = false)
                return@withContext Result.failure(err)
            }

            if (entry.sizeBytes <= 0L) {
                val err = ModelRepositoryException(
                    ModelErrorCode.MANIFEST_PARSE_FAILED,
                    "模型清單中的檔案大小無效（${entry.sizeBytes} bytes）。"
                )
                publishModelError(safeId, err, canRetry = false)
                return@withContext Result.failure(err)
            }

            val requiredBytes = requiredStorageBytes(entry.sizeBytes)
            val availableBytes = availableBytesProvider()
            if (availableBytes < requiredBytes) {
                val err = ModelRepositoryException(
                    ModelErrorCode.INSUFFICIENT_STORAGE,
                    "儲存空間不足：需要 ${formatMiB(requiredBytes)}，目前可用 ${formatMiB(availableBytes)}。"
                )
                publishModelError(safeId, err, canRetry = false)
                return@withContext Result.failure(err)
            }

            val job = currentCoroutineContext()[Job]
            if (job != null) {
                activeDownloadJobs[safeId] = job
            }

            val partFile = partFileFor(safeId)
            val targetFile = modelFileFor(safeId)

            try {
                if (partFile.exists() && partFile.length() > entry.sizeBytes) {
                    partFile.delete()
                }

                // If a complete .part already exists on disk from a previous interrupted verification, verify directly
                if (partFile.exists() && partFile.length() == entry.sizeBytes) {
                    return@withContext verifyAndPromotePart(entry, partFile, targetFile)
                }

                val maxAttempts = 1 + retryBackoffMs.size
                var lastFailure: Exception? = null
                var attempt = 1
                while (attempt <= maxAttempts) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val existingBytes = if (partFile.exists()) partFile.length() else 0L
                        val result = executeRangeDownloadAttempt(
                            entry = entry,
                            partFile = partFile,
                            resumeFromByte = existingBytes,
                            attempt = attempt
                        )
                        if (result == DownloadAttemptOutcome.RESTART_FROM_ZERO) {
                            partFile.delete()
                            // Do not burn all retries on a stale range offset; retry immediately if attempts left
                            if (attempt < maxAttempts) {
                                attempt++
                                continue
                            } else {
                                throw IOException("伺服器拒絕續傳偏移量 (HTTP 416)")
                            }
                        }
                        lastFailure = null
                        break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: ModelRepositoryException) {
                        lastFailure = e
                        break
                    } catch (e: Exception) {
                        lastFailure = e
                        if (attempt < maxAttempts) {
                            delayFn(retryBackoffMs[attempt - 1])
                        }
                    }
                    attempt++
                }

                if (lastFailure != null) {
                    partFile.delete()
                    val err = (lastFailure as? ModelRepositoryException)
                        ?: ModelRepositoryException(
                            ModelErrorCode.NETWORK_RETRY_EXHAUSTED,
                            "模型下載失敗（已重試 ${retryBackoffMs.size} 次）：${lastFailure.message}",
                            lastFailure
                        )
                    publishModelError(safeId, err, canRetry = true)
                    return@withContext Result.failure(err)
                }

                return@withContext verifyAndPromotePart(entry, partFile, targetFile)
            } catch (ce: CancellationException) {
                partFile.delete()
                val err = ModelRepositoryException(
                    ModelErrorCode.CANCELLED,
                    "已取消模型下載並清除暫存檔。",
                    ce
                )
                publishModelError(safeId, err, canRetry = true)
                throw ce
            } finally {
                activeDownloadJobs.remove(safeId)
                activeCalls.remove(safeId)
            }
        }

    fun cancelDownload(modelId: String) {
        val safeId = sanitizeModelId(modelId) ?: return
        activeCalls[safeId]?.cancel()
        activeDownloadJobs[safeId]?.cancel()
        runCatching { partFileFor(safeId).delete() }
    }

    fun cancelAllDownloads() {
        val ids = (activeCalls.keys + activeDownloadJobs.keys).toSet()
        for (id in ids) {
            cancelDownload(id)
        }
    }

    suspend fun deleteModel(modelId: String): Unit = withContext(ioDispatcher) {
        ensureLoaded()
        val safeId = sanitizeModelId(modelId) ?: return@withContext
        cancelDownload(safeId)
        modelFileFor(safeId).delete()
        partFileFor(safeId).delete()
        stateMutex.withLock {
            val mutable = installedRegistry.records.toMutableMap()
            mutable.remove(safeId)
            installedRegistry = installedRegistry.copy(records = mutable)
            persistRegistryToDisk()
            rebuildStateLocked()
            ensureActiveModeSupportedLocked()
        }
    }

    suspend fun selectEngineMode(
        mode: AiEngineMode,
        quietIfMissing: Boolean = false
    ): AiEngineMode = withContext(ioDispatcher) {
        stateMutex.withLock {
            val resolved = when (mode) {
                AiEngineMode.GEOMETRIC_FALLBACK -> AiEngineMode.GEOMETRIC_FALLBACK
                AiEngineMode.LIGHT_FAST -> {
                    if (hasReadyModelForTierLocked(AiModelTier.LIGHT_FAST)) {
                        AiEngineMode.LIGHT_FAST
                    } else {
                        AiEngineMode.GEOMETRIC_FALLBACK
                    }
                }
                AiEngineMode.PRECISION_HEAVY -> {
                    if (hasReadyModelForTierLocked(AiModelTier.PRECISION_HEAVY)) {
                        AiEngineMode.PRECISION_HEAVY
                    } else {
                        AiEngineMode.GEOMETRIC_FALLBACK
                    }
                }
            }
            _state.update {
                it.copy(
                    activeEngineMode = resolved,
                    fallbackBannerMessage = if (!quietIfMissing &&
                        resolved == AiEngineMode.GEOMETRIC_FALLBACK &&
                        mode != AiEngineMode.GEOMETRIC_FALLBACK
                    ) {
                        "所需端側模型尚未下載或未通過驗證，已切換至幾何備援模式。"
                    } else {
                        null
                    }
                )
            }
            resolved
        }
    }

    fun getInstalledModelFile(modelId: String): File? {
        val safeId = sanitizeModelId(modelId) ?: return null
        val record = installedRegistry.records[safeId] ?: return null
        val f = File(record.localPath)
        return if (f.exists() && f.isFile && f.length() > 0L) f else null
    }

    fun getTotalInstalledBytes(): Long {
        return installedRegistry.records.values.sumOf { record ->
            val file = File(record.localPath)
            if (file.exists()) file.length() else 0L
        }
    }

    private enum class DownloadAttemptOutcome {
        COMPLETE,
        RESTART_FROM_ZERO
    }

    private suspend fun executeRangeDownloadAttempt(
        entry: ModelManifestEntry,
        partFile: File,
        resumeFromByte: Long,
        attempt: Int
    ): DownloadAttemptOutcome {
        val reqBuilder = Request.Builder().url(entry.downloadUrl).get()
        if (resumeFromByte > 0L) {
            reqBuilder.header("Range", "bytes=$resumeFromByte-")
        }
        val call = resolvedCallFactory.newCall(reqBuilder.build())
        activeCalls[entry.modelId] = call

        call.execute().use { response ->
            if (response.code == 416) {
                return DownloadAttemptOutcome.RESTART_FROM_ZERO
            }
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("HTTP ${response.code} while downloading ${entry.modelId}")
            }

            val appendMode = (response.code == 206 && resumeFromByte > 0L)
            if (!appendMode && partFile.exists()) {
                partFile.delete()
            }
            var bytesWrittenTotal = if (appendMode) resumeFromByte else 0L
            val totalExpected = entry.sizeBytes.coerceAtLeast(1L)

            publishDownloadProgress(
                modelId = entry.modelId,
                bytesDownloaded = bytesWrittenTotal,
                totalBytes = totalExpected,
                attempt = attempt
            )

            val bodyStream = response.body?.byteStream()
                ?: throw IOException("Empty download response stream")
            bodyStream.use { input ->
                FileOutputStream(partFile, appendMode).use { output ->
                    val buffer = ByteArray(DEFAULT_STREAM_BUFFER_SIZE)
                    var lastReportBytes = bytesWrittenTotal
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (read > 0) {
                            output.write(buffer, 0, read)
                            bytesWrittenTotal += read
                            if (bytesWrittenTotal - lastReportBytes >= PROGRESS_REPORT_STEP_BYTES ||
                                bytesWrittenTotal >= totalExpected
                            ) {
                                lastReportBytes = bytesWrittenTotal
                                publishDownloadProgress(
                                    modelId = entry.modelId,
                                    bytesDownloaded = bytesWrittenTotal,
                                    totalBytes = totalExpected,
                                    attempt = attempt
                                )
                            }
                        }
                    }
                    output.fd.sync()
                }
            }
        }
        return DownloadAttemptOutcome.COMPLETE
    }

    private suspend fun verifyAndPromotePart(
        entry: ModelManifestEntry,
        partFile: File,
        targetFile: File
    ): Result<InstalledModelRecord> {
        updateSingleModelDownloadState(entry.modelId, ModelDownloadState.Verifying)

        val actualSize = partFile.length()
        if (actualSize != entry.sizeBytes) {
            partFile.delete()
            val err = ModelRepositoryException(
                ModelErrorCode.SIZE_MISMATCH,
                "模型檔案大小不符（預期 ${entry.sizeBytes} bytes，實際 $actualSize bytes），已自動切換回幾何備援模式。"
            )
            triggerTamperOrVerificationFallback(entry.modelId, err)
            return Result.failure(err)
        }

        val actualSha256 = computeSha256Hex(partFile)
        val expectedSha256 = entry.sha256.trim().lowercase(Locale.US)
        if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
            partFile.delete()
            val err = ModelRepositoryException(
                ModelErrorCode.SHA256_MISMATCH,
                "SHA-256 校驗失敗（預期 $expectedSha256，實際 $actualSha256），已刪除異常檔案並切換回幾何備援模式。"
            )
            triggerTamperOrVerificationFallback(entry.modelId, err)
            return Result.failure(err)
        }

        // Atomic promote .part -> final .onnx file
        val stagingOld = File(modelsRootDir, "${entry.modelId}.onnx.bak")
        if (stagingOld.exists()) stagingOld.delete()
        if (targetFile.exists()) {
            targetFile.renameTo(stagingOld)
        }
        val moved = partFile.renameTo(targetFile)
        if (!moved) {
            try {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            } catch (e: Exception) {
                if (stagingOld.exists() && !targetFile.exists()) {
                    stagingOld.renameTo(targetFile)
                }
                val err = ModelRepositoryException(
                    ModelErrorCode.MANIFEST_FETCH_FAILED,
                    "無法寫入驗證後模型檔案：${e.message}",
                    e
                )
                publishModelError(entry.modelId, err, canRetry = true)
                return Result.failure(err)
            }
        }
        if (stagingOld.exists()) stagingOld.delete()

        val record = InstalledModelRecord(
            modelId = entry.modelId,
            tier = entry.tier,
            installedVersion = entry.version,
            installedSha256 = actualSha256,
            localPath = targetFile.absolutePath,
            sizeBytes = targetFile.length(),
            installedAtEpochMs = clockMs()
        )

        stateMutex.withLock {
            val mutable = installedRegistry.records.toMutableMap()
            mutable[entry.modelId] = record
            installedRegistry = installedRegistry.copy(records = mutable)
            persistRegistryToDisk()
            rebuildStateLocked(promoteReadyModelId = entry.modelId)
        }

        return Result.success(record)
    }

    private suspend fun triggerTamperOrVerificationFallback(
        modelId: String,
        err: ModelRepositoryException
    ) {
        stateMutex.withLock {
            _state.update { current ->
                val updatedMap = current.models.toMutableMap()
                val existing = updatedMap[modelId]
                val errorState = ModelDownloadState.Error(
                    errorCode = err.errorCode,
                    message = err.message,
                    canRetry = true
                )
                updatedMap[modelId] = if (existing != null) {
                    existing.copy(downloadState = errorState)
                } else {
                    ModelCatalogItemState(
                        modelId = modelId,
                        remoteEntry = cachedManifest?.models?.firstOrNull { it.modelId == modelId },
                        installedRecord = installedRegistry.records[modelId],
                        hasUpdate = false,
                        downloadState = errorState
                    )
                }
                current.copy(
                    activeEngineMode = AiEngineMode.GEOMETRIC_FALLBACK,
                    fallbackBannerMessage = err.message,
                    models = updatedMap
                )
            }
        }
    }

    private suspend fun publishDownloadProgress(
        modelId: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        attempt: Int
    ) {
        val fraction = (bytesDownloaded.toFloat() / totalBytes.coerceAtLeast(1L).toFloat())
            .coerceIn(0f, 1f)
        updateSingleModelDownloadState(
            modelId = modelId,
            downloadState = ModelDownloadState.Downloading(
                bytesDownloaded = bytesDownloaded,
                totalBytes = totalBytes,
                progressFraction = fraction,
                attempt = attempt
            )
        )
    }

    private suspend fun publishModelError(
        modelId: String,
        err: ModelRepositoryException,
        canRetry: Boolean
    ) {
        updateSingleModelDownloadState(
            modelId = modelId,
            downloadState = ModelDownloadState.Error(
                errorCode = err.errorCode,
                message = err.message,
                canRetry = canRetry
            )
        )
    }

    private suspend fun updateSingleModelDownloadState(
        modelId: String,
        downloadState: ModelDownloadState
    ) {
        stateMutex.withLock {
            _state.update { current ->
                val updatedMap = current.models.toMutableMap()
                val existing = updatedMap[modelId]
                updatedMap[modelId] = if (existing != null) {
                    existing.copy(downloadState = downloadState)
                } else {
                    ModelCatalogItemState(
                        modelId = modelId,
                        remoteEntry = cachedManifest?.models?.firstOrNull { it.modelId == modelId },
                        installedRecord = installedRegistry.records[modelId],
                        hasUpdate = false,
                        downloadState = downloadState
                    )
                }
                current.copy(models = updatedMap)
            }
        }
    }

    private fun rebuildStateLocked(promoteReadyModelId: String? = null) {
        val remoteById = cachedManifest?.models?.associateBy { it.modelId } ?: emptyMap()
        val installedById = installedRegistry.records
        val allIds = (remoteById.keys + installedById.keys).toSortedSet()
        val previousStates = _state.value.models

        val items = LinkedHashMap<String, ModelCatalogItemState>(allIds.size)
        for (id in allIds) {
            val remote = remoteById[id]
            val installed = installedById[id]
            val hasUpdate = if (remote != null && installed != null) {
                remote.version != installed.installedVersion ||
                    !remote.sha256.trim().equals(installed.installedSha256.trim(), ignoreCase = true)
            } else {
                false
            }
            val prevDownload = if (id == promoteReadyModelId) null else previousStates[id]?.downloadState
            val resolvedDownloadState = when {
                prevDownload is ModelDownloadState.Downloading ||
                    prevDownload is ModelDownloadState.Verifying ||
                    prevDownload is ModelDownloadState.Error -> prevDownload
                installed != null -> ModelDownloadState.Ready(
                    installedVersion = installed.installedVersion,
                    remoteVersion = remote?.version,
                    hasUpdate = hasUpdate,
                    localPath = installed.localPath,
                    sizeBytes = installed.sizeBytes
                )
                else -> ModelDownloadState.NotDownloaded
            }
            items[id] = ModelCatalogItemState(
                modelId = id,
                remoteEntry = remote,
                installedRecord = installed,
                hasUpdate = hasUpdate,
                downloadState = resolvedDownloadState
            )
        }

        _state.update {
            it.copy(
                manifestUrl = manifestUrl,
                manifestVersion = cachedManifest?.manifestVersion,
                models = items
            )
        }
    }

    private fun ensureActiveModeSupportedLocked() {
        val currentMode = _state.value.activeEngineMode
        val supported = when (currentMode) {
            AiEngineMode.GEOMETRIC_FALLBACK -> true
            AiEngineMode.LIGHT_FAST -> hasReadyModelForTierLocked(AiModelTier.LIGHT_FAST)
            AiEngineMode.PRECISION_HEAVY -> hasReadyModelForTierLocked(AiModelTier.PRECISION_HEAVY)
        }
        if (!supported) {
            _state.update {
                it.copy(
                    activeEngineMode = AiEngineMode.GEOMETRIC_FALLBACK,
                    fallbackBannerMessage = "目前模型已移除或失效，已切換回幾何備援模式。"
                )
            }
        }
    }

    private fun hasReadyModelForTierLocked(tier: AiModelTier): Boolean {
        return installedRegistry.records.values.any { record ->
            record.tier == tier && File(record.localPath).let { it.exists() && it.length() > 0L }
        }
    }

    private fun loadRegistryFromDisk(): InstalledModelsRegistry {
        if (!installedRegistryFile.exists()) return InstalledModelsRegistry()
        return try {
            json.decodeFromString(InstalledModelsRegistry.serializer(), installedRegistryFile.readText())
        } catch (_: Exception) {
            InstalledModelsRegistry()
        }
    }

    private fun persistRegistryToDisk() {
        try {
            installedRegistryFile.writeText(
                json.encodeToString(InstalledModelsRegistry.serializer(), installedRegistry)
            )
        } catch (_: Exception) {
        }
    }

    private fun loadManifestCacheFromDisk(): ModelsManifest? {
        if (!manifestCacheFile.exists()) return null
        return try {
            json.decodeFromString(ModelsManifest.serializer(), manifestCacheFile.readText())
        } catch (_: Exception) {
            null
        }
    }

    private fun persistManifestCacheToDisk(manifest: ModelsManifest) {
        try {
            manifestCacheFile.writeText(
                json.encodeToString(ModelsManifest.serializer(), manifest)
            )
        } catch (_: Exception) {
        }
    }

    private fun pruneMissingInstalledFiles() {
        val valid = installedRegistry.records.filterValues { record ->
            val file = File(record.localPath)
            file.exists() && file.isFile && file.length() > 0L
        }
        if (valid.size != installedRegistry.records.size) {
            installedRegistry = installedRegistry.copy(records = valid)
            persistRegistryToDisk()
        }
    }

    private fun validateRemoteUrl(
        url: String,
        checkDisallowedExtensions: Boolean
    ): ModelRepositoryException? {
        val lower = url.lowercase(Locale.US)
        val isHttps = lower.startsWith("https://")
        val isAllowedHttp = allowCleartextForTests && lower.startsWith("http://")
        if (!isHttps && !isAllowedHttp) {
            return ModelRepositoryException(
                ModelErrorCode.INSECURE_URL,
                "模型下載僅允許 HTTPS 安全連線：$url"
            )
        }
        if (checkDisallowedExtensions) {
            val pathOnly = lower.substringBefore('?').substringBefore('#')
            if (DISALLOWED_EXECUTABLE_EXTENSIONS.any { pathOnly.endsWith(it) }) {
                return ModelRepositoryException(
                    ModelErrorCode.UNSUPPORTED_ARTIFACT,
                    "基於系統完整性政策，禁止下載可執行檔格式（僅允許純模型權重）。"
                )
            }
        }
        return null
    }

    private fun sanitizeModelId(modelId: String): String? {
        if (modelId.isBlank() || modelId.contains("..") || modelId.contains('/') || modelId.contains('\\')) {
            return null
        }
        return modelId.trim()
    }

    private fun modelFileFor(modelId: String): File = File(modelsRootDir, "$modelId.onnx")

    private fun partFileFor(modelId: String): File = File(modelsRootDir, "$modelId.onnx.part")

    companion object {
        const val DEFAULT_MANIFEST_URL =
            "https://github.com/pixel-measure-ai/models/releases/latest/download/models_manifest.json"
        const val STORAGE_BUFFER_BYTES = 50L * 1024L * 1024L
        const val STORAGE_HEADROOM_MULTIPLIER = 1.2
        val DEFAULT_RETRY_BACKOFF_MS = longArrayOf(1_000L, 2_000L, 4_000L)
        private const val DEFAULT_STREAM_BUFFER_SIZE = 32 * 1024
        private const val PROGRESS_REPORT_STEP_BYTES = 64L * 1024L
        private val DISALLOWED_EXECUTABLE_EXTENSIONS = listOf(".dex", ".jar", ".so", ".apk", ".oat")

        fun requiredStorageBytes(modelSizeBytes: Long): Long {
            val safeSize = modelSizeBytes.coerceAtLeast(0L)
            return ceil(safeSize * STORAGE_HEADROOM_MULTIPLIER).toLong() + STORAGE_BUFFER_BYTES
        }

        fun computeSha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(32 * 1024)
            FileInputStream(file).use { fis ->
                while (true) {
                    val read = fis.read(buffer)
                    if (read == -1) break
                    if (read > 0) {
                        digest.update(buffer, 0, read)
                    }
                }
            }
            return digest.digest().joinToString(separator = "") { b ->
                "%02x".format(Locale.US, b.toInt() and 0xFF)
            }
        }

        private fun formatMiB(bytes: Long): String {
            val mib = bytes / (1024.0 * 1024.0)
            return String.format(Locale.US, "%.1f MB", mib)
        }

        private fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
        }

        fun create(
            context: Context,
            manifestUrl: String = DEFAULT_MANIFEST_URL,
            callFactory: Call.Factory? = null
        ): AiModelRepository {
            val modelsDir = File(context.filesDir, "ai_models")
            return AiModelRepository(
                modelsRootDir = modelsDir,
                currentAppVersionCode = BuildConfig.VERSION_CODE,
                availableBytesProvider = {
                    runCatching {
                        val stat = StatFs(modelsDir.absolutePath)
                        stat.availableBytes
                    }.getOrDefault(0L)
                },
                callFactory = callFactory,
                initialManifestUrl = manifestUrl,
                autoLoadInInit = false
            )
        }
    }
}
