package com.example.logic.ai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Tier classification for on-device measurement AI models.
 */
@Serializable
enum class AiModelTier {
    LIGHT_FAST,
    PRECISION_HEAVY
}

/**
 * Active runtime execution mode for AI-assisted vertex / surround depth features.
 */
@Serializable
enum class AiEngineMode {
    LIGHT_FAST,
    PRECISION_HEAVY,
    GEOMETRIC_FALLBACK
}

/**
 * Functional role of an ONNX model weight entry in the pipeline.
 */
@Serializable
enum class AiModelRole {
    AREA_SEG_LIGHT,
    AREA_SAM_ENCODER,
    AREA_SAM_DECODER,
    VOLUME_DEPTH,
    OTHER
}

/**
 * Remote `models_manifest.json` root payload.
 */
@Serializable
data class ModelsManifest(
    @SerialName("manifest_version")
    val manifestVersion: Int,
    @SerialName("published_at")
    val publishedAt: String? = null,
    @SerialName("notes")
    val notes: String? = null,
    @SerialName("models")
    val models: List<ModelManifestEntry> = emptyList()
)

/**
 * Single downloadable ONNX weight record inside `models_manifest.json`.
 */
@Serializable
data class ModelManifestEntry(
    @SerialName("model_id")
    val modelId: String,
    @SerialName("tier")
    val tier: AiModelTier,
    @SerialName("version")
    val version: String,
    @SerialName("download_url")
    val downloadUrl: String,
    @SerialName("sha256")
    val sha256: String,
    @SerialName("size_bytes")
    val sizeBytes: Long,
    @SerialName("min_app_version")
    val minAppVersion: Int,
    @SerialName("display_name")
    val displayName: String = modelId,
    @SerialName("role")
    val role: AiModelRole = AiModelRole.OTHER,
    @SerialName("quantization")
    val quantization: String? = null,
    @SerialName("opset")
    val opset: Int? = null,
    @SerialName("input_shape")
    val inputShape: List<Int> = emptyList()
)

/**
 * Local registry record of a verified and installed model file in app-private storage.
 */
@Serializable
data class InstalledModelRecord(
    @SerialName("model_id")
    val modelId: String,
    @SerialName("tier")
    val tier: AiModelTier,
    @SerialName("installed_version")
    val installedVersion: String,
    @SerialName("installed_sha256")
    val installedSha256: String,
    @SerialName("local_path")
    val localPath: String,
    @SerialName("size_bytes")
    val sizeBytes: Long,
    @SerialName("installed_at_epoch_ms")
    val installedAtEpochMs: Long
)

@Serializable
data class InstalledModelsRegistry(
    @SerialName("records")
    val records: Map<String, InstalledModelRecord> = emptyMap(),
    @SerialName("manifest_url")
    val manifestUrl: String? = null
)

enum class ModelErrorCode {
    MANIFEST_FETCH_FAILED,
    MANIFEST_PARSE_FAILED,
    MODEL_NOT_FOUND,
    INSECURE_URL,
    UNSUPPORTED_ARTIFACT,
    INSUFFICIENT_STORAGE,
    INCOMPATIBLE_APP_VERSION,
    NETWORK_RETRY_EXHAUSTED,
    CANCELLED,
    SIZE_MISMATCH,
    SHA256_MISMATCH
}

sealed interface ModelDownloadState {
    data object NotDownloaded : ModelDownloadState

    data class Downloading(
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val progressFraction: Float,
        val attempt: Int
    ) : ModelDownloadState

    data object Verifying : ModelDownloadState

    data class Ready(
        val installedVersion: String,
        val remoteVersion: String?,
        val hasUpdate: Boolean,
        val localPath: String,
        val sizeBytes: Long
    ) : ModelDownloadState

    data class Error(
        val errorCode: ModelErrorCode,
        val message: String,
        val canRetry: Boolean
    ) : ModelDownloadState
}

data class ModelCatalogItemState(
    val modelId: String,
    val remoteEntry: ModelManifestEntry?,
    val installedRecord: InstalledModelRecord?,
    val hasUpdate: Boolean,
    val downloadState: ModelDownloadState
)

data class AiModelRepositoryState(
    val manifestUrl: String,
    val manifestVersion: Int? = null,
    val isRefreshingManifest: Boolean = false,
    val lastManifestError: String? = null,
    val activeEngineMode: AiEngineMode = AiEngineMode.GEOMETRIC_FALLBACK,
    val fallbackBannerMessage: String? = null,
    val models: Map<String, ModelCatalogItemState> = emptyMap()
) {
    val hasAnyUpdateAvailable: Boolean
        get() = models.values.any { it.hasUpdate }
}

class ModelRepositoryException(
    val errorCode: ModelErrorCode,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)
