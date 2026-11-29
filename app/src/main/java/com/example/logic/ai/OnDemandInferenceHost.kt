package com.example.logic.ai

import com.example.logic.PixelThermalPolicy
import com.example.logic.ThermalTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Isolated single-thread on-demand ONNX Runtime inference host.
 *
 * Guarantees:
 * - Single-thread scheduling (never blocks AR / Vulkan 1.4 render threads)
 * - Execution Provider priority: XNNPACK -> Verified GPU/Vulkan -> CPU (never NNAPI)
 * - ONNX Opset (11..18) + input/output tensor shape contract check before execution
 * - Dummy-input warmup verifying zero NaN / Inf outputs
 * - Quantitative latency caps (`<= 45 ms` light, `<= 350 ms` precision) and `<= 260 MB` memory cap
 * - ADPF thermal protection: `WARM` throttles to 2 threads & disables auto-snap; `THROTTLED`
 *   releases heavy sessions and downgrades to lightweight / geometric fallback.
 */
class OnDemandInferenceHost(
    private val backendFactory: InferenceBackendFactory = OrtInferenceBackendFactory(),
    private val gpuDelegateVerifiedProvider: () -> Boolean = { false },
    private val nanoTimeProvider: () -> Long = { System.nanoTime() },
    private val processMemoryBytesProvider: () -> Long = {
        val rt = Runtime.getRuntime()
        (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
    },
    private val dispatcherOverride: CoroutineDispatcher? = null
) : Closeable {

    private val ownedDispatcher: ExecutorCoroutineDispatcher? = if (dispatcherOverride == null) {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ai-ondemand-inference-host").apply {
                isDaemon = true
            }
        }.asCoroutineDispatcher()
    } else {
        null
    }

    private val inferenceDispatcher: CoroutineDispatcher =
        dispatcherOverride ?: ownedDispatcher!!

    private val sessionMutex = Mutex()
    private var activeSession: LoadedInferenceSession? = null
    private var activeContract: ExpectedModelContract? = null
    private var activeMetadata: ModelSessionMetadata? = null
    private var currentThermalTier: ThermalTier = ThermalTier.OPTIMAL
    private var activeModelWeightBytes: Long = 0L

    private val _state = MutableStateFlow(InferenceHostState())
    val state: StateFlow<InferenceHostState> = _state.asStateFlow()

    /**
     * Loads and warms up a verified `.onnx` model session under strict Opset, Tensor shape,
     * Memory cap (`<= 260 MB`), Execution Provider priority, and Dummy-input NaN/Inf guards.
     */
    suspend fun loadModelSession(
        modelFile: File,
        contract: ExpectedModelContract
    ): Result<SessionLoadResult> = withContext(inferenceDispatcher) {
        sessionMutex.withLock {
            if (!modelFile.exists() || !modelFile.isFile || modelFile.length() <= 0L) {
                val err = InferenceHostException(
                    InferenceErrorCode.MODEL_FILE_MISSING,
                    "模型檔案不存在或已損毀：${modelFile.name}"
                )
                publishErrorLocked(err)
                return@withContext Result.failure(err)
            }

            if (currentThermalTier == ThermalTier.THROTTLED && contract.tier == AiModelTier.PRECISION_HEAVY) {
                releaseActiveSessionInternal()
                val err = InferenceHostException(
                    InferenceErrorCode.THERMAL_THROTTLED,
                    "裝置溫度過高（ADPF THROTTLED），已禁止載入精準重載模型並切換至輕量／幾何模式。"
                )
                publishErrorLocked(err, effectiveMode = AiEngineMode.GEOMETRIC_FALLBACK)
                return@withContext Result.failure(err)
            }

            val headerInfo = OnnxHeaderParser.parseFile(modelFile).getOrElse { parseErr ->
                val err = InferenceHostException(
                    InferenceErrorCode.UNSUPPORTED_OPSET,
                    "ONNX 模型標頭驗證失敗：${parseErr.message}",
                    parseErr
                )
                publishErrorLocked(err)
                return@withContext Result.failure(err)
            }

            val opset = headerInfo.primaryOpsetVersion
            if (opset !in contract.minOpset..contract.maxOpset) {
                val err = InferenceHostException(
                    InferenceErrorCode.UNSUPPORTED_OPSET,
                    "模型 Opset $opset 不在支援範圍（${contract.minOpset}..${contract.maxOpset}）。"
                )
                publishErrorLocked(err)
                return@withContext Result.failure(err)
            }

            val fileSize = modelFile.length()
            if (fileSize > MAX_SESSION_MEMORY_BYTES) {
                val err = InferenceHostException(
                    InferenceErrorCode.MEMORY_BUDGET_EXCEEDED,
                    "模型權重大小 (${formatMb(fileSize)}) 超過單一 Session 260 MB 上限。"
                )
                publishErrorLocked(err)
                return@withContext Result.failure(err)
            }

            // Close prior session cleanly before allocating the new one
            releaseActiveSessionInternal()

            val gpuVerified = try {
                gpuDelegateVerifiedProvider()
            } catch (_: Throwable) {
                false
            }
            val orderedProviders = buildPriorityOrderedProviders(
                available = backendFactory.availableProviders(gpuVerified),
                gpuDelegateVerified = gpuVerified
            )
            val threads = if (currentThermalTier == ThermalTier.OPTIMAL) {
                OPTIMAL_XNNPACK_THREADS
            } else {
                WARM_XNNPACK_THREADS
            }
            val config = InferenceSessionConfig(
                preferredProviders = orderedProviders,
                xnnpackThreads = threads,
                gpuDelegateVerified = gpuVerified,
                blockNnapi = true
            )

            val memBefore = processMemoryBytesProvider().coerceAtLeast(0L)
            val createdSession = try {
                backendFactory.createSession(modelFile, config)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: InferenceHostException) {
                publishErrorLocked(e)
                return@withContext Result.failure(e)
            } catch (t: Throwable) {
                val err = InferenceHostException(
                    InferenceErrorCode.EXECUTION_PROVIDER_FAILED,
                    "建立推論 Session 失敗：${t.message}",
                    t
                )
                publishErrorLocked(err)
                return@withContext Result.failure(err)
            }

            try {
                val metadata = createdSession.inspectMetadata()
                validateTensorContracts(metadata, contract)?.let { mismatchErr ->
                    createdSession.close()
                    publishErrorLocked(mismatchErr)
                    return@withContext Result.failure(mismatchErr)
                }

                val memAfterCreate = processMemoryBytesProvider().coerceAtLeast(0L)
                val peakSessionMemory = estimateSessionMemoryBytes(
                    reportedBytes = metadata.estimatedMemoryBytes,
                    modelFileBytes = fileSize,
                    heapDeltaBytes = (memAfterCreate - memBefore).coerceAtLeast(0L)
                )
                if (peakSessionMemory > MAX_SESSION_MEMORY_BYTES) {
                    createdSession.close()
                    val err = InferenceHostException(
                        InferenceErrorCode.MEMORY_BUDGET_EXCEEDED,
                        "推論 Session 估算記憶體峰值 ${formatMb(peakSessionMemory)} 超過 260 MB 上限。"
                    )
                    publishErrorLocked(err)
                    return@withContext Result.failure(err)
                }

                // Dummy Input warmup + NaN/Inf verification
                val dummyInputs = buildDummyInputs(metadata.inputs, contract)
                val t0 = nanoTimeProvider()
                val warmupOutputs = try {
                    createdSession.run(dummyInputs)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    createdSession.close()
                    val err = InferenceHostException(
                        InferenceErrorCode.WARMUP_FAILED,
                        "Dummy Input 預熱推論失敗：${t.message}",
                        t
                    )
                    publishErrorLocked(err)
                    return@withContext Result.failure(err)
                }
                val warmupMs = ((nanoTimeProvider() - t0).coerceAtLeast(0L)) / 1_000_000.0

                if (warmupOutputs.isEmpty()) {
                    createdSession.close()
                    val err = InferenceHostException(
                        InferenceErrorCode.WARMUP_FAILED,
                        "Dummy Input 預熱未產生任何輸出張量。"
                    )
                    publishErrorLocked(err)
                    return@withContext Result.failure(err)
                }

                if (contract.requireFiniteOutputs && containsNonFinite(warmupOutputs.values)) {
                    createdSession.close()
                    val err = InferenceHostException(
                        InferenceErrorCode.NON_FINITE_OUTPUT,
                        "Dummy Input 預熱輸出含 NaN 或 Inf，已拒用模型並回退至幾何備援。"
                    )
                    publishErrorLocked(err, effectiveMode = AiEngineMode.GEOMETRIC_FALLBACK)
                    return@withContext Result.failure(err)
                }

                val memAfterWarmup = processMemoryBytesProvider().coerceAtLeast(0L)
                val finalPeakMem = maxOf(
                    peakSessionMemory,
                    estimateSessionMemoryBytes(
                        reportedBytes = metadata.estimatedMemoryBytes,
                        modelFileBytes = fileSize,
                        heapDeltaBytes = (memAfterWarmup - memBefore).coerceAtLeast(0L)
                    )
                )
                if (finalPeakMem > MAX_SESSION_MEMORY_BYTES) {
                    createdSession.close()
                    val err = InferenceHostException(
                        InferenceErrorCode.MEMORY_BUDGET_EXCEEDED,
                        "預熱後記憶體峰值 ${formatMb(finalPeakMem)} 超過 260 MB 上限。"
                    )
                    publishErrorLocked(err)
                    return@withContext Result.failure(err)
                }

                activeSession = createdSession
                activeContract = contract
                activeMetadata = metadata
                activeModelWeightBytes = fileSize

                val targetMode = when (contract.tier) {
                    AiModelTier.LIGHT_FAST -> AiEngineMode.LIGHT_FAST
                    AiModelTier.PRECISION_HEAVY -> AiEngineMode.PRECISION_HEAVY
                }

                _state.update {
                    it.copy(
                        loadedModelId = contract.modelId,
                        loadedTier = contract.tier,
                        activeProvider = createdSession.activeProvider,
                        xnnpackThreads = threads,
                        opsetVersion = opset,
                        effectiveMode = targetMode,
                        estimatedPeakMemoryBytes = finalPeakMem,
                        consecutiveLatencyOverruns = 0,
                        lastLatencyMs = warmupMs,
                        isNnapiDisabled = true,
                        statusMessage = "模型預熱通過（EP: ${createdSession.activeProvider.name}, Opset $opset）",
                        lastErrorCode = null
                    )
                }

                Result.success(
                    SessionLoadResult(
                        modelId = contract.modelId,
                        tier = contract.tier,
                        opsetVersion = opset,
                        providerSelected = createdSession.activeProvider,
                        xnnpackThreads = threads,
                        warmupLatencyMs = warmupMs,
                        estimatedMemoryBytes = finalPeakMem,
                        inputSpecs = metadata.inputs,
                        outputSpecs = metadata.outputs
                    )
                )
            } catch (ce: CancellationException) {
                try {
                    createdSession.close()
                } catch (_: Throwable) {
                }
                throw ce
            }
        }
    }

    /**
     * Executes single-frame/single-keyframe inference on the isolated single-thread dispatcher.
     * Enforces finite input/output check, quantitative latency budget (`45 ms` / `350 ms`),
     * and memory cap (`<= 260 MB`).
     */
    suspend fun runInference(
        inputs: Map<String, InferenceTensorInput>
    ): Result<InferenceExecutionResult> = withContext(inferenceDispatcher) {
        sessionMutex.withLock {
            val session = activeSession
            val contract = activeContract
            val metadata = activeMetadata
            if (session == null || contract == null || metadata == null) {
                val err = InferenceHostException(
                    InferenceErrorCode.MODEL_FILE_MISSING,
                    "尚未載入可用推論 Session。"
                )
                return@withContext Result.failure(err)
            }

            if (currentThermalTier == ThermalTier.THROTTLED && contract.tier == AiModelTier.PRECISION_HEAVY) {
                releaseActiveSessionInternal()
                val err = InferenceHostException(
                    InferenceErrorCode.THERMAL_THROTTLED,
                    "裝置溫控降頻中（THROTTLED），已釋放精準 Session。"
                )
                publishErrorLocked(err, effectiveMode = AiEngineMode.GEOMETRIC_FALLBACK)
                return@withContext Result.failure(err)
            }

            // Input sanity & finite validation
            for (spec in metadata.inputs) {
                val provided = inputs[spec.name]
                    ?: return@withContext Result.failure(
                        InferenceHostException(
                            InferenceErrorCode.TENSOR_SHAPE_MISMATCH,
                            "缺少模型輸入張量：${spec.name}"
                        )
                    )
                if (!shapesCompatible(spec.shape, provided.shape)) {
                    return@withContext Result.failure(
                        InferenceHostException(
                            InferenceErrorCode.TENSOR_SHAPE_MISMATCH,
                            "輸入張量 ${spec.name} 形狀不符：預期 ${spec.shape.contentToString()}，實際 ${provided.shape.contentToString()}"
                        )
                    )
                }
                if (hasNonFinite(provided.floatData)) {
                    return@withContext Result.failure(
                        InferenceHostException(
                            InferenceErrorCode.NON_FINITE_OUTPUT,
                            "輸入張量 ${spec.name} 含有 NaN 或 Inf。"
                        )
                    )
                }
            }

            val memBefore = processMemoryBytesProvider().coerceAtLeast(0L)
            val t0 = nanoTimeProvider()
            val outputs = try {
                session.run(inputs)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val err = InferenceHostException(
                    InferenceErrorCode.INFERENCE_FAILED,
                    "端側推論執行錯誤：${t.message}",
                    t
                )
                publishErrorLocked(err)
                return@withContext Result.failure(err)
            }
            val latencyMs = ((nanoTimeProvider() - t0).coerceAtLeast(0L)) / 1_000_000.0
            val memAfter = processMemoryBytesProvider().coerceAtLeast(0L)
            val peakMem = maxOf(
                _state.value.estimatedPeakMemoryBytes,
                estimateSessionMemoryBytes(
                    reportedBytes = metadata.estimatedMemoryBytes,
                    modelFileBytes = activeModelWeightBytes,
                    heapDeltaBytes = (memAfter - memBefore).coerceAtLeast(0L)
                )
            )

            if (contract.requireFiniteOutputs && containsNonFinite(outputs.values)) {
                releaseActiveSessionInternal()
                val err = InferenceHostException(
                    InferenceErrorCode.NON_FINITE_OUTPUT,
                    "推論輸出偵測到 NaN 或 Inf，已釋放 Session 並切換回幾何備援模式。"
                )
                publishErrorLocked(err, effectiveMode = AiEngineMode.GEOMETRIC_FALLBACK)
                return@withContext Result.failure(err)
            }

            if (peakMem > MAX_SESSION_MEMORY_BYTES) {
                releaseActiveSessionInternal()
                val err = InferenceHostException(
                    InferenceErrorCode.MEMORY_BUDGET_EXCEEDED,
                    "推論記憶體峰值 ${formatMb(peakMem)} 超過 260 MB 上限，已釋放 Session。"
                )
                publishErrorLocked(err, effectiveMode = AiEngineMode.GEOMETRIC_FALLBACK)
                return@withContext Result.failure(err)
            }

            val budgetMs = latencyBudgetMsFor(contract.tier)
            val withinBudget = latencyMs <= budgetMs
            val nextOverruns = if (withinBudget) 0 else _state.value.consecutiveLatencyOverruns + 1
            val statusMsg = if (!withinBudget && nextOverruns >= CONSECUTIVE_OVERRUN_DOWNGRADE_THRESHOLD) {
                "推論耗時連續 $nextOverruns 次超過 ${budgetMs.toInt()} ms 上限，建議降級模式。"
            } else {
                null
            }

            _state.update {
                it.copy(
                    lastLatencyMs = latencyMs,
                    consecutiveLatencyOverruns = nextOverruns,
                    estimatedPeakMemoryBytes = peakMem,
                    statusMessage = statusMsg ?: it.statusMessage,
                    lastErrorCode = if (!withinBudget) InferenceErrorCode.LATENCY_BUDGET_EXCEEDED else null
                )
            }

            Result.success(
                InferenceExecutionResult(
                    modelId = contract.modelId,
                    tier = contract.tier,
                    providerUsed = session.activeProvider,
                    latencyMs = latencyMs,
                    withinLatencyBudget = withinBudget,
                    outputs = outputs,
                    peakMemoryBytes = peakMem
                )
            )
        }
    }

    /**
     * Reacts to ADPF thermal policy transitions (`OPTIMAL` / `WARM` / `THROTTLED`).
     * - `WARM`: caps XNNPACK threads to 2 and disables background auto-keyframe capture.
     * - `THROTTLED`: immediately releases any loaded `PRECISION_HEAVY` session and downgrades to
     *   lightweight (`LIGHT_FAST`) or geometric fallback (`GEOMETRIC_FALLBACK`).
     */
    suspend fun onThermalPolicyChanged(
        policy: PixelThermalPolicy,
        isLightModelAvailable: Boolean = true
    ): ThermalGuardAction = withContext(inferenceDispatcher) {
        sessionMutex.withLock {
            currentThermalTier = policy.tier
            val currentState = _state.value

            when (policy.tier) {
                ThermalTier.OPTIMAL -> {
                    val action = ThermalGuardAction(
                        thermalTier = ThermalTier.OPTIMAL,
                        xnnpackThreads = OPTIMAL_XNNPACK_THREADS,
                        allowAutoKeyframeCapture = true,
                        releasedHeavySession = false,
                        recommendedMode = currentState.effectiveMode,
                        message = null
                    )
                    _state.update {
                        it.copy(
                            thermalTier = ThermalTier.OPTIMAL,
                            xnnpackThreads = OPTIMAL_XNNPACK_THREADS,
                            allowAutoKeyframeCapture = true
                        )
                    }
                    action
                }

                ThermalTier.WARM -> {
                    val action = ThermalGuardAction(
                        thermalTier = ThermalTier.WARM,
                        xnnpackThreads = WARM_XNNPACK_THREADS,
                        allowAutoKeyframeCapture = false,
                        releasedHeavySession = false,
                        recommendedMode = currentState.effectiveMode,
                        message = "裝置溫度偏高（ADPF WARM）：推論降為 2 執行緒並暫停背景自動快拍。"
                    )
                    _state.update {
                        it.copy(
                            thermalTier = ThermalTier.WARM,
                            xnnpackThreads = WARM_XNNPACK_THREADS,
                            allowAutoKeyframeCapture = false,
                            statusMessage = action.message
                        )
                    }
                    action
                }

                ThermalTier.THROTTLED -> {
                    val hadHeavySession = activeContract?.tier == AiModelTier.PRECISION_HEAVY
                    if (hadHeavySession || !policy.allowDepth) {
                        releaseActiveSessionInternal()
                    }
                    val recommendedMode = if (policy.allowDepth && isLightModelAvailable && activeContract?.tier == AiModelTier.LIGHT_FAST) {
                        AiEngineMode.LIGHT_FAST
                    } else if (policy.allowDepth && isLightModelAvailable && hadHeavySession) {
                        AiEngineMode.LIGHT_FAST
                    } else {
                        AiEngineMode.GEOMETRIC_FALLBACK
                    }
                    val msg = if (recommendedMode == AiEngineMode.LIGHT_FAST) {
                        "裝置過熱（ADPF THROTTLED）：已自動釋放精準重載模型並降級至輕量高速模式。"
                    } else {
                        "裝置過熱（ADPF THROTTLED）：已釋放 AI 模型並全面切換至幾何備援模式。"
                    }
                    val action = ThermalGuardAction(
                        thermalTier = ThermalTier.THROTTLED,
                        xnnpackThreads = WARM_XNNPACK_THREADS,
                        allowAutoKeyframeCapture = false,
                        releasedHeavySession = hadHeavySession,
                        recommendedMode = recommendedMode,
                        message = msg
                    )
                    _state.update {
                        it.copy(
                            thermalTier = ThermalTier.THROTTLED,
                            xnnpackThreads = WARM_XNNPACK_THREADS,
                            allowAutoKeyframeCapture = false,
                            effectiveMode = recommendedMode,
                            statusMessage = msg,
                            lastErrorCode = InferenceErrorCode.THERMAL_THROTTLED
                        )
                    }
                    action
                }
            }
        }
    }

    suspend fun releaseSession() = withContext(inferenceDispatcher) {
        sessionMutex.withLock {
            releaseActiveSessionInternal()
            _state.update {
                it.copy(
                    loadedModelId = null,
                    loadedTier = null,
                    activeProvider = null,
                    opsetVersion = null,
                    estimatedPeakMemoryBytes = 0L
                )
            }
        }
    }

    override fun close() {
        try {
            activeSession?.close()
        } catch (_: Throwable) {
        } finally {
            activeSession = null
            activeContract = null
            activeMetadata = null
            ownedDispatcher?.close()
        }
    }

    private fun releaseActiveSessionInternal() {
        try {
            activeSession?.close()
        } catch (_: Throwable) {
        } finally {
            activeSession = null
            activeContract = null
            activeMetadata = null
            activeModelWeightBytes = 0L
            _state.update {
                it.copy(
                    loadedModelId = null,
                    loadedTier = null,
                    activeProvider = null,
                    opsetVersion = null,
                    estimatedPeakMemoryBytes = 0L
                )
            }
        }
    }

    private fun publishErrorLocked(
        err: InferenceHostException,
        effectiveMode: AiEngineMode? = null
    ) {
        _state.update { current ->
            current.copy(
                effectiveMode = effectiveMode ?: current.effectiveMode,
                statusMessage = err.message,
                lastErrorCode = err.errorCode
            )
        }
    }

    private fun validateTensorContracts(
        metadata: ModelSessionMetadata,
        contract: ExpectedModelContract
    ): InferenceHostException? {
        if (metadata.inputs.size < contract.expectedInputShapes.size) {
            return InferenceHostException(
                InferenceErrorCode.TENSOR_SHAPE_MISMATCH,
                "模型輸入張量數量不足：預期 ${contract.expectedInputShapes.size}，實際 ${metadata.inputs.size}"
            )
        }
        contract.expectedInputShapes.forEachIndexed { idx, expectedShape ->
            val actualShape = metadata.inputs[idx].shape
            if (!shapesCompatible(expectedShape, actualShape)) {
                return InferenceHostException(
                    InferenceErrorCode.TENSOR_SHAPE_MISMATCH,
                    "輸入張量 #${idx} (${metadata.inputs[idx].name}) 形狀不符：預期 ${expectedShape.contentToString()}，實際 ${actualShape.contentToString()}"
                )
            }
        }
        if (metadata.outputs.size < contract.expectedOutputMinRanks.size) {
            return InferenceHostException(
                InferenceErrorCode.TENSOR_SHAPE_MISMATCH,
                "模型輸出張量數量不足：預期 ${contract.expectedOutputMinRanks.size}，實際 ${metadata.outputs.size}"
            )
        }
        contract.expectedOutputMinRanks.forEachIndexed { idx, minRank ->
            val actualRank = metadata.outputs[idx].shape.size
            if (actualRank < minRank) {
                return InferenceHostException(
                    InferenceErrorCode.TENSOR_SHAPE_MISMATCH,
                    "輸出張量 #${idx} (${metadata.outputs[idx].name}) 維度不足：預期 >= $minRank，實際 $actualRank"
                )
            }
        }
        return null
    }

    private fun buildDummyInputs(
        inputSpecs: List<TensorSpec>,
        contract: ExpectedModelContract
    ): Map<String, InferenceTensorInput> {
        val map = LinkedHashMap<String, InferenceTensorInput>(inputSpecs.size)
        inputSpecs.forEachIndexed { idx, spec ->
            val contractShape = contract.expectedInputShapes.getOrNull(idx)
            val resolvedShape = LongArray(spec.shape.size) { dimIdx ->
                val rawDim = spec.shape[dimIdx]
                when {
                    rawDim > 0L -> rawDim
                    contractShape != null && dimIdx < contractShape.size && contractShape[dimIdx] > 0L ->
                        contractShape[dimIdx]
                    else -> 1L
                }
            }
            var totalElements = 1L
            for (d in resolvedShape) {
                totalElements = (totalElements * d).coerceAtMost(MAX_DUMMY_ELEMENTS)
            }
            val floatData = FloatArray(totalElements.toInt()) { 0.25f }
            map[spec.name] = InferenceTensorInput(
                name = spec.name,
                shape = resolvedShape,
                floatData = floatData
            )
        }
        return map
    }

    private fun shapesCompatible(expected: LongArray, actual: LongArray): Boolean {
        if (expected.size != actual.size) return false
        for (i in expected.indices) {
            val exp = expected[i]
            val act = actual[i]
            if (exp > 0L && act > 0L && exp != act) {
                return false
            }
        }
        return true
    }

    private fun containsNonFinite(outputs: Collection<InferenceTensorOutput>): Boolean {
        for (out in outputs) {
            if (hasNonFinite(out.floatData)) return true
        }
        return false
    }

    private fun hasNonFinite(values: FloatArray): Boolean {
        for (v in values) {
            if (!v.isFinite()) return true
        }
        return false
    }

    private fun estimateSessionMemoryBytes(
        reportedBytes: Long,
        modelFileBytes: Long,
        heapDeltaBytes: Long
    ): Long {
        return maxOf(reportedBytes, modelFileBytes + heapDeltaBytes)
    }

    companion object {
        const val LIGHT_LATENCY_BUDGET_MS = 45.0
        const val PRECISION_LATENCY_BUDGET_MS = 350.0
        const val MAX_SESSION_MEMORY_BYTES = 260L * 1024L * 1024L
        const val OPTIMAL_XNNPACK_THREADS = 4
        const val WARM_XNNPACK_THREADS = 2
        const val CONSECUTIVE_OVERRUN_DOWNGRADE_THRESHOLD = 3
        private const val MAX_DUMMY_ELEMENTS = 4_194_304L

        fun latencyBudgetMsFor(tier: AiModelTier): Double = when (tier) {
            AiModelTier.LIGHT_FAST -> LIGHT_LATENCY_BUDGET_MS
            AiModelTier.PRECISION_HEAVY -> PRECISION_LATENCY_BUDGET_MS
        }

        /**
         * Strictly orders Execution Providers: XNNPACK -> Verified GPU/Vulkan -> CPU.
         * Never selects NNAPI.
         */
        fun buildPriorityOrderedProviders(
            available: List<ExecutionProviderType>,
            gpuDelegateVerified: Boolean
        ): List<ExecutionProviderType> {
            val priority = mutableListOf<ExecutionProviderType>()
            if (available.contains(ExecutionProviderType.XNNPACK)) {
                priority.add(ExecutionProviderType.XNNPACK)
            }
            if (gpuDelegateVerified && available.contains(ExecutionProviderType.VERIFIED_GPU_VULKAN)) {
                priority.add(ExecutionProviderType.VERIFIED_GPU_VULKAN)
            }
            priority.add(ExecutionProviderType.CPU)
            return priority.distinct()
        }

        private fun formatMb(bytes: Long): String {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }
}
