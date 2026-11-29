package com.example.logic.ai

import com.example.logic.PixelThermalPolicy
import com.example.logic.ThermalTier
import java.io.File

/**
 * Execution provider selection order (deprecated Android NNAPI is strictly excluded).
 */
enum class ExecutionProviderType {
    XNNPACK,
    VERIFIED_GPU_VULKAN,
    CPU
}

enum class TensorDataType {
    FLOAT32,
    FLOAT16,
    UINT8,
    INT8,
    INT64,
    UNKNOWN
}

data class TensorSpec(
    val name: String,
    val dataType: TensorDataType = TensorDataType.FLOAT32,
    val shape: LongArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TensorSpec) return false
        return name == other.name && dataType == other.dataType && shape.contentEquals(other.shape)
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + dataType.hashCode()
        result = 31 * result + shape.contentHashCode()
        return result
    }
}

/**
 * Expected tensor & opset contract for a downloaded model before accepting it for AR inference.
 */
data class ExpectedModelContract(
    val modelId: String,
    val tier: AiModelTier,
    val expectedInputShapes: List<LongArray>,
    val expectedOutputMinRanks: List<Int> = listOf(2),
    val minOpset: Long = 11L,
    val maxOpset: Long = 18L,
    val requireFiniteOutputs: Boolean = true
)

data class ModelSessionMetadata(
    val inputs: List<TensorSpec>,
    val outputs: List<TensorSpec>,
    val estimatedMemoryBytes: Long = 0L
)

enum class InferenceErrorCode {
    MODEL_FILE_MISSING,
    UNSUPPORTED_OPSET,
    TENSOR_SHAPE_MISMATCH,
    EXECUTION_PROVIDER_FAILED,
    WARMUP_FAILED,
    NON_FINITE_OUTPUT,
    LATENCY_BUDGET_EXCEEDED,
    MEMORY_BUDGET_EXCEEDED,
    THERMAL_THROTTLED,
    INFERENCE_FAILED
}

class InferenceHostException(
    val errorCode: InferenceErrorCode,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)

data class InferenceTensorInput(
    val name: String,
    val shape: LongArray,
    val floatData: FloatArray
)

data class InferenceTensorOutput(
    val name: String,
    val shape: LongArray,
    val floatData: FloatArray
)

data class InferenceExecutionResult(
    val modelId: String,
    val tier: AiModelTier,
    val providerUsed: ExecutionProviderType,
    val latencyMs: Double,
    val withinLatencyBudget: Boolean,
    val outputs: Map<String, InferenceTensorOutput>,
    val peakMemoryBytes: Long
)

data class SessionLoadResult(
    val modelId: String,
    val tier: AiModelTier,
    val opsetVersion: Long,
    val providerSelected: ExecutionProviderType,
    val xnnpackThreads: Int,
    val warmupLatencyMs: Double,
    val estimatedMemoryBytes: Long,
    val inputSpecs: List<TensorSpec>,
    val outputSpecs: List<TensorSpec>
)

data class InferenceHostState(
    val loadedModelId: String? = null,
    val loadedTier: AiModelTier? = null,
    val activeProvider: ExecutionProviderType? = null,
    val xnnpackThreads: Int = 4,
    val opsetVersion: Long? = null,
    val thermalTier: ThermalTier = ThermalTier.OPTIMAL,
    val effectiveMode: AiEngineMode = AiEngineMode.GEOMETRIC_FALLBACK,
    val allowAutoKeyframeCapture: Boolean = true,
    val consecutiveLatencyOverruns: Int = 0,
    val lastLatencyMs: Double? = null,
    val estimatedPeakMemoryBytes: Long = 0L,
    val isNnapiDisabled: Boolean = true,
    val statusMessage: String? = null,
    val lastErrorCode: InferenceErrorCode? = null
)

data class InferenceSessionConfig(
    val preferredProviders: List<ExecutionProviderType>,
    val xnnpackThreads: Int,
    val gpuDelegateVerified: Boolean,
    val blockNnapi: Boolean = true
)

/**
 * Backend abstraction decoupling ONNX Runtime native execution from deterministic JVM Smoke Tests.
 */
interface LoadedInferenceSession : AutoCloseable {
    val activeProvider: ExecutionProviderType
    fun inspectMetadata(): ModelSessionMetadata
    fun run(inputs: Map<String, InferenceTensorInput>): Map<String, InferenceTensorOutput>
}

interface InferenceBackendFactory {
    fun availableProviders(gpuDelegateVerified: Boolean): List<ExecutionProviderType>

    fun createSession(
        modelFile: File,
        config: InferenceSessionConfig
    ): LoadedInferenceSession
}

data class ThermalGuardAction(
    val thermalTier: ThermalTier,
    val xnnpackThreads: Int,
    val allowAutoKeyframeCapture: Boolean,
    val releasedHeavySession: Boolean,
    val recommendedMode: AiEngineMode,
    val message: String?
)

fun PixelThermalPolicy.toThermalTier(): ThermalTier = tier
