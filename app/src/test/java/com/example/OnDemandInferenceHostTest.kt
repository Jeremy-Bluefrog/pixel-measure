package com.example

import android.os.PowerManager
import com.example.logic.PixelPerformanceMonitor
import com.example.logic.ThermalTier
import com.example.logic.ai.AiEngineMode
import com.example.logic.ai.AiModelTier
import com.example.logic.ai.ExecutionProviderType
import com.example.logic.ai.ExpectedModelContract
import com.example.logic.ai.InferenceBackendFactory
import com.example.logic.ai.InferenceErrorCode
import com.example.logic.ai.InferenceHostException
import com.example.logic.ai.InferenceSessionConfig
import com.example.logic.ai.InferenceTensorInput
import com.example.logic.ai.InferenceTensorOutput
import com.example.logic.ai.LoadedInferenceSession
import com.example.logic.ai.ModelSessionMetadata
import com.example.logic.ai.OnDemandInferenceHost
import com.example.logic.ai.TensorDataType
import com.example.logic.ai.TensorSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class OnDemandInferenceHostTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `execution provider priority picks XNNPACK then verified GPU Vulkan then CPU and never NNAPI`() = runBlocking {
        val modelFile = writeSyntheticOnnxFile("light_op17.onnx", opsetVersion = 17L)
        val contract = ExpectedModelContract(
            modelId = "yolo11n_seg_int8",
            tier = AiModelTier.LIGHT_FAST,
            expectedInputShapes = listOf(longArrayOf(1, 3, 64, 64)),
            expectedOutputMinRanks = listOf(2)
        )

        // Case 1: XNNPACK + Verified GPU + CPU all available -> picks XNNPACK first
        var capturedConfig: InferenceSessionConfig? = null
        val factoryAll = scriptedFactory(
            available = listOf(
                ExecutionProviderType.CPU,
                ExecutionProviderType.VERIFIED_GPU_VULKAN,
                ExecutionProviderType.XNNPACK
            ),
            onConfig = { capturedConfig = it }
        )
        OnDemandInferenceHost(
            backendFactory = factoryAll,
            gpuDelegateVerifiedProvider = { true }
        ).use { host ->
            val res = host.loadModelSession(modelFile, contract)
            assertTrue(res.isSuccess)
            assertEquals(ExecutionProviderType.XNNPACK, res.getOrThrow().providerSelected)
            assertEquals(
                listOf(
                    ExecutionProviderType.XNNPACK,
                    ExecutionProviderType.VERIFIED_GPU_VULKAN,
                    ExecutionProviderType.CPU
                ),
                capturedConfig!!.preferredProviders
            )
            assertTrue(capturedConfig!!.blockNnapi)
            assertTrue(host.state.value.isNnapiDisabled)
        }

        // Case 2: No XNNPACK, Verified GPU/Vulkan available -> picks VERIFIED_GPU_VULKAN
        val factoryGpu = scriptedFactory(
            available = listOf(ExecutionProviderType.CPU, ExecutionProviderType.VERIFIED_GPU_VULKAN)
        )
        OnDemandInferenceHost(
            backendFactory = factoryGpu,
            gpuDelegateVerifiedProvider = { true }
        ).use { host ->
            val res = host.loadModelSession(modelFile, contract)
            assertTrue(res.isSuccess)
            assertEquals(ExecutionProviderType.VERIFIED_GPU_VULKAN, res.getOrThrow().providerSelected)
        }

        // Case 3: No XNNPACK and GPU unverified -> skips GPU and falls back to CPU
        OnDemandInferenceHost(
            backendFactory = factoryGpu,
            gpuDelegateVerifiedProvider = { false }
        ).use { host ->
            val res = host.loadModelSession(modelFile, contract)
            assertTrue(res.isSuccess)
            assertEquals(ExecutionProviderType.CPU, res.getOrThrow().providerSelected)
        }
    }

    @Test
    fun `onnx opset outside 11 to 18 and tensor shape mismatch are rejected before inference`() = runBlocking {
        val contract = ExpectedModelContract(
            modelId = "da2_small_q8",
            tier = AiModelTier.PRECISION_HEAVY,
            expectedInputShapes = listOf(longArrayOf(1, 3, 64, 64)),
            expectedOutputMinRanks = listOf(3)
        )
        val factory = scriptedFactory(
            available = listOf(ExecutionProviderType.XNNPACK, ExecutionProviderType.CPU),
            inputShape = longArrayOf(1, 3, 64, 64),
            outputShape = longArrayOf(1, 64, 64)
        )

        OnDemandInferenceHost(backendFactory = factory).use { host ->
            // Opset 9 -> blocked
            val opset9File = writeSyntheticOnnxFile("old_op9.onnx", opsetVersion = 9L)
            val res9 = host.loadModelSession(opset9File, contract)
            assertTrue(res9.isFailure)
            assertEquals(
                InferenceErrorCode.UNSUPPORTED_OPSET,
                (res9.exceptionOrNull() as InferenceHostException).errorCode
            )

            // Opset 20 -> blocked
            val opset20File = writeSyntheticOnnxFile("new_op20.onnx", opsetVersion = 20L)
            val res20 = host.loadModelSession(opset20File, contract)
            assertTrue(res20.isFailure)
            assertEquals(
                InferenceErrorCode.UNSUPPORTED_OPSET,
                (res20.exceptionOrNull() as InferenceHostException).errorCode
            )

            // Valid Opset 17 passes
            val opset17File = writeSyntheticOnnxFile("valid_op17.onnx", opsetVersion = 17L)
            assertTrue(host.loadModelSession(opset17File, contract).isSuccess)
        }

        // Tensor shape mismatch closes session cleanly
        var sessionClosed = false
        val mismatchFactory = scriptedFactory(
            available = listOf(ExecutionProviderType.XNNPACK),
            inputShape = longArrayOf(1, 3, 128, 128), // does not match 64x64
            outputShape = longArrayOf(1, 128, 128),
            onClose = { sessionClosed = true }
        )
        OnDemandInferenceHost(backendFactory = mismatchFactory).use { host ->
            val opset17File = writeSyntheticOnnxFile("mismatch.onnx", opsetVersion = 17L)
            val res = host.loadModelSession(opset17File, contract)
            assertTrue(res.isFailure)
            assertEquals(
                InferenceErrorCode.TENSOR_SHAPE_MISMATCH,
                (res.exceptionOrNull() as InferenceHostException).errorCode
            )
            assertTrue("Mismatched session must be closed", sessionClosed)
        }
    }

    @Test
    fun `warmup NaN and runtime Infinity trigger session quarantine and GEOMETRIC_FALLBACK`() = runBlocking {
        val modelFile = writeSyntheticOnnxFile("nan_guard.onnx", opsetVersion = 17L)
        val contract = ExpectedModelContract(
            modelId = "yolo11n_seg_int8",
            tier = AiModelTier.LIGHT_FAST,
            expectedInputShapes = listOf(longArrayOf(1, 3, 16, 16)),
            expectedOutputMinRanks = listOf(2)
        )

        // Subtest A: NaN during dummy warmup
        var closedOnWarmup = false
        val nanWarmupFactory = scriptedFactory(
            available = listOf(ExecutionProviderType.XNNPACK),
            inputShape = longArrayOf(1, 3, 16, 16),
            outputShape = longArrayOf(1, 16),
            outputGenerator = { floatArrayOf(0.5f, Float.NaN, 0.2f) },
            onClose = { closedOnWarmup = true }
        )
        OnDemandInferenceHost(backendFactory = nanWarmupFactory).use { host ->
            val res = host.loadModelSession(modelFile, contract)
            assertTrue(res.isFailure)
            assertEquals(
                InferenceErrorCode.NON_FINITE_OUTPUT,
                (res.exceptionOrNull() as InferenceHostException).errorCode
            )
            assertTrue(closedOnWarmup)
            assertEquals(AiEngineMode.GEOMETRIC_FALLBACK, host.state.value.effectiveMode)
            assertNull(host.state.value.loadedModelId)
        }

        // Subtest B: Valid warmup, then +Infinity during live inference
        var runCount = 0
        var closedOnInf = false
        val infRuntimeFactory = scriptedFactory(
            available = listOf(ExecutionProviderType.XNNPACK),
            inputShape = longArrayOf(1, 3, 16, 16),
            outputShape = longArrayOf(1, 16),
            outputGenerator = {
                runCount++
                if (runCount == 1) floatArrayOf(0.1f, 0.8f) else floatArrayOf(0.1f, Float.POSITIVE_INFINITY)
            },
            onClose = { closedOnInf = true }
        )
        OnDemandInferenceHost(backendFactory = infRuntimeFactory).use { host ->
            assertTrue(host.loadModelSession(modelFile, contract).isSuccess)
            val input = mapOf(
                "image" to InferenceTensorInput(
                    name = "image",
                    shape = longArrayOf(1, 3, 16, 16),
                    floatData = FloatArray(1 * 3 * 16 * 16) { 0.5f }
                )
            )
            val infRes = host.runInference(input)
            assertTrue(infRes.isFailure)
            assertEquals(
                InferenceErrorCode.NON_FINITE_OUTPUT,
                (infRes.exceptionOrNull() as InferenceHostException).errorCode
            )
            assertTrue(closedOnInf)
            assertEquals(AiEngineMode.GEOMETRIC_FALLBACK, host.state.value.effectiveMode)
            assertNull(host.state.value.loadedModelId)
        }
    }

    @Test
    fun `latency budgets and 260MB session memory cap are enforced deterministically`() = runBlocking {
        val modelFile = writeSyntheticOnnxFile("budget.onnx", opsetVersion = 17L)
        val lightContract = ExpectedModelContract(
            modelId = "yolo11n_seg_int8",
            tier = AiModelTier.LIGHT_FAST,
            expectedInputShapes = listOf(longArrayOf(1, 3, 8, 8)),
            expectedOutputMinRanks = listOf(2)
        )

        val clockNs = AtomicLong(0L)
        var stepLatencyNs = 20_000_000L // 20 ms warmup
        val factory = scriptedFactory(
            available = listOf(ExecutionProviderType.XNNPACK),
            inputShape = longArrayOf(1, 3, 8, 8),
            outputShape = longArrayOf(1, 8),
            onRun = { clockNs.addAndGet(stepLatencyNs) }
        )

        OnDemandInferenceHost(
            backendFactory = factory,
            nanoTimeProvider = { clockNs.get() }
        ).use { host ->
            assertTrue(host.loadModelSession(modelFile, lightContract).isSuccess)
            val input = mapOf(
                "image" to InferenceTensorInput(
                    name = "image",
                    shape = longArrayOf(1, 3, 8, 8),
                    floatData = FloatArray(1 * 3 * 8 * 8) { 0.5f }
                )
            )

            // Within 45ms light budget
            stepLatencyNs = 32_000_000L
            val ok = host.runInference(input).getOrThrow()
            assertTrue(ok.withinLatencyBudget)
            assertEquals(32.0, ok.latencyMs, 0.01)
            assertEquals(0, host.state.value.consecutiveLatencyOverruns)

            // 3 consecutive overruns (> 45ms) trigger budget flag
            stepLatencyNs = 54_000_000L
            repeat(3) {
                val slow = host.runInference(input).getOrThrow()
                assertFalse(slow.withinLatencyBudget)
            }
            assertEquals(3, host.state.value.consecutiveLatencyOverruns)
            assertEquals(InferenceErrorCode.LATENCY_BUDGET_EXCEEDED, host.state.value.lastErrorCode)
        }

        // Memory > 260 MB rejected cleanly
        val memHeavyFactory = scriptedFactory(
            available = listOf(ExecutionProviderType.XNNPACK),
            inputShape = longArrayOf(1, 3, 8, 8),
            outputShape = longArrayOf(1, 8),
            reportedMemoryBytes = 275L * 1024L * 1024L
        )
        OnDemandInferenceHost(backendFactory = memHeavyFactory).use { host ->
            val res = host.loadModelSession(modelFile, lightContract)
            assertTrue(res.isFailure)
            assertEquals(
                InferenceErrorCode.MEMORY_BUDGET_EXCEEDED,
                (res.exceptionOrNull() as InferenceHostException).errorCode
            )
        }
    }

    @Test
    fun `ADPF WARM throttles threads and stops auto snap while THROTTLED releases heavy session and runs isolated on worker thread`() = runBlocking {
        val modelFile = writeSyntheticOnnxFile("heavy.onnx", opsetVersion = 17L)
        val precisionContract = ExpectedModelContract(
            modelId = "da2_small_q8",
            tier = AiModelTier.PRECISION_HEAVY,
            expectedInputShapes = listOf(longArrayOf(1, 3, 16, 16)),
            expectedOutputMinRanks = listOf(3)
        )

        var closedHeavySession = false
        var inferenceThreadName = ""
        val callerThreadName = Thread.currentThread().name

        val factory = scriptedFactory(
            available = listOf(ExecutionProviderType.XNNPACK, ExecutionProviderType.CPU),
            inputShape = longArrayOf(1, 3, 16, 16),
            outputShape = longArrayOf(1, 16, 16),
            onRun = { inferenceThreadName = Thread.currentThread().name },
            onClose = { closedHeavySession = true }
        )

        OnDemandInferenceHost(backendFactory = factory).use { host ->
            val loadRes = host.loadModelSession(modelFile, precisionContract).getOrThrow()
            assertEquals(4, loadRes.xnnpackThreads)
            assertEquals(AiEngineMode.PRECISION_HEAVY, host.state.value.effectiveMode)
            assertTrue(
                "Inference must run on isolated host worker thread, not $callerThreadName",
                inferenceThreadName.startsWith("ai-ondemand-inference-host") &&
                    inferenceThreadName != callerThreadName
            )

            // WARM -> 2 threads, auto-keyframe disabled, heavy session retained
            val warmPolicy = PixelPerformanceMonitor.evaluateThermalPolicy(
                thermalStatus = PowerManager.THERMAL_STATUS_MODERATE,
                userHighFps = true,
                userHighDef = true
            )
            assertEquals(ThermalTier.WARM, warmPolicy.tier)
            val warmAction = host.onThermalPolicyChanged(warmPolicy, isLightModelAvailable = true)
            assertEquals(2, warmAction.xnnpackThreads)
            assertFalse(warmAction.allowAutoKeyframeCapture)
            assertFalse(warmAction.releasedHeavySession)
            assertFalse(closedHeavySession)
            assertEquals(2, host.state.value.xnnpackThreads)
            assertFalse(host.state.value.allowAutoKeyframeCapture)

            // THROTTLED -> heavy session immediately released & downgraded
            val throttledPolicy = PixelPerformanceMonitor.evaluateThermalPolicy(
                thermalStatus = PowerManager.THERMAL_STATUS_SEVERE,
                userHighFps = true,
                userHighDef = true
            )
            assertEquals(ThermalTier.THROTTLED, throttledPolicy.tier)
            val throttledAction = host.onThermalPolicyChanged(throttledPolicy, isLightModelAvailable = true)
            assertTrue(throttledAction.releasedHeavySession)
            assertTrue(closedHeavySession)
            assertNull(host.state.value.loadedModelId)
            assertEquals(AiEngineMode.GEOMETRIC_FALLBACK, throttledAction.recommendedMode)

            // Attempting to reload PRECISION_HEAVY while THROTTLED is blocked
            val blockedReload = host.loadModelSession(modelFile, precisionContract)
            assertTrue(blockedReload.isFailure)
            assertEquals(
                InferenceErrorCode.THERMAL_THROTTLED,
                (blockedReload.exceptionOrNull() as InferenceHostException).errorCode
            )
        }
    }

    private fun scriptedFactory(
        available: List<ExecutionProviderType>,
        inputShape: LongArray = longArrayOf(1, 3, 64, 64),
        outputShape: LongArray = longArrayOf(1, 64),
        reportedMemoryBytes: Long = 48L * 1024L * 1024L,
        outputGenerator: () -> FloatArray = { floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f) },
        onConfig: (InferenceSessionConfig) -> Unit = {},
        onRun: () -> Unit = {},
        onClose: () -> Unit = {}
    ): InferenceBackendFactory {
        return object : InferenceBackendFactory {
            override fun availableProviders(gpuDelegateVerified: Boolean): List<ExecutionProviderType> {
                return if (gpuDelegateVerified) {
                    available
                } else {
                    available.filter { it != ExecutionProviderType.VERIFIED_GPU_VULKAN }
                }
            }

            override fun createSession(
                modelFile: File,
                config: InferenceSessionConfig
            ): LoadedInferenceSession {
                onConfig(config)
                val chosen = config.preferredProviders.firstOrNull { available.contains(it) }
                    ?: ExecutionProviderType.CPU
                return object : LoadedInferenceSession {
                    override val activeProvider: ExecutionProviderType = chosen

                    override fun inspectMetadata(): ModelSessionMetadata {
                        return ModelSessionMetadata(
                            inputs = listOf(TensorSpec("image", TensorDataType.FLOAT32, inputShape)),
                            outputs = listOf(TensorSpec("output", TensorDataType.FLOAT32, outputShape)),
                            estimatedMemoryBytes = reportedMemoryBytes
                        )
                    }

                    override fun run(
                        inputs: Map<String, InferenceTensorInput>
                    ): Map<String, InferenceTensorOutput> {
                        onRun()
                        val data = outputGenerator()
                        return mapOf(
                            "output" to InferenceTensorOutput(
                                name = "output",
                                shape = outputShape,
                                floatData = data
                            )
                        )
                    }

                    override fun close() {
                        onClose()
                    }
                }
            }
        }
    }

    /**
     * Builds a real minimal ONNX `ModelProto` binary header with `ir_version = 9` and
     * `opset_import { domain = "", version = opsetVersion }`.
     */
    private fun writeSyntheticOnnxFile(name: String, opsetVersion: Long): File {
        val opsetBytes = ByteArrayOutputStream().apply {
            // field 2 (version), wire type 0 (varint) -> tag = (2 << 3) | 0 = 0x10
            write(0x10)
            writeVarint(opsetVersion)
        }.toByteArray()

        val modelProto = ByteArrayOutputStream().apply {
            // field 1 (ir_version), wire type 0 -> tag = 0x08
            write(0x08)
            writeVarint(9L)
            // field 8 (opset_import), wire type 2 -> tag = (8 << 3) | 2 = 0x42
            write(0x42)
            writeVarint(opsetBytes.size.toLong())
            write(opsetBytes)
        }.toByteArray()

        val file = File(tempFolder.root, name)
        file.writeBytes(modelProto)
        return file
    }

    private fun ByteArrayOutputStream.writeVarint(value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                write(v.toInt())
                return
            }
            write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
    }
}
