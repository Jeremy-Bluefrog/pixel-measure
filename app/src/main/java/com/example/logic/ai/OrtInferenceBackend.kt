package com.example.logic.ai

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.FloatBuffer
import java.util.EnumSet

/**
 * Production ONNX Runtime Mobile (`onnxruntime-android:1.23.2`, 16 KB aligned) backend.
 * Enforces Execution Provider priority: XNNPACK -> Verified GPU/Vulkan -> CPU fallback.
 * Deprecated Android NNAPI is strictly excluded.
 */
class OrtInferenceBackendFactory : InferenceBackendFactory {

    override fun availableProviders(gpuDelegateVerified: Boolean): List<ExecutionProviderType> {
        val ortProviders: EnumSet<OrtProvider> = try {
            OrtEnvironment.getAvailableProviders()
        } catch (_: Throwable) {
            EnumSet.of(OrtProvider.CPU)
        }
        val ordered = mutableListOf<ExecutionProviderType>()
        if (ortProviders.contains(OrtProvider.XNNPACK)) {
            ordered.add(ExecutionProviderType.XNNPACK)
        }
        if (gpuDelegateVerified && hasNonNnapiVulkanOrGpuProvider(ortProviders)) {
            ordered.add(ExecutionProviderType.VERIFIED_GPU_VULKAN)
        }
        ordered.add(ExecutionProviderType.CPU)
        return ordered.distinct()
    }

    override fun createSession(
        modelFile: File,
        config: InferenceSessionConfig
    ): LoadedInferenceSession {
        require(config.blockNnapi) { "Deprecated Android NNAPI must remain blocked." }
        val env = OrtEnvironment.getEnvironment()
        val ortProviders: EnumSet<OrtProvider> = try {
            OrtEnvironment.getAvailableProviders()
        } catch (_: Throwable) {
            EnumSet.of(OrtProvider.CPU)
        }

        val options = OrtSession.SessionOptions()
        var selectedProvider = ExecutionProviderType.CPU
        try {
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)

            // Try providers strictly in caller-specified order (XNNPACK -> VERIFIED_GPU_VULKAN -> CPU).
            // Never invoke options.addNnapi().
            for (candidate in config.preferredProviders) {
                when (candidate) {
                    ExecutionProviderType.XNNPACK -> {
                        if (ortProviders.contains(OrtProvider.XNNPACK)) {
                            val threads = config.xnnpackThreads.coerceIn(1, 4)
                            options.setIntraOpNumThreads(1)
                            options.addConfigEntry("session.intra_op.allow_spinning", "0")
                            options.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                            selectedProvider = ExecutionProviderType.XNNPACK
                            break
                        }
                    }

                    ExecutionProviderType.VERIFIED_GPU_VULKAN -> {
                        if (config.gpuDelegateVerified && hasNonNnapiVulkanOrGpuProvider(ortProviders)) {
                            selectedProvider = ExecutionProviderType.VERIFIED_GPU_VULKAN
                            break
                        }
                    }

                    ExecutionProviderType.CPU -> {
                        options.setIntraOpNumThreads(config.xnnpackThreads.coerceIn(1, 4))
                        selectedProvider = ExecutionProviderType.CPU
                        break
                    }
                }
            }

            if (selectedProvider == ExecutionProviderType.CPU) {
                options.setIntraOpNumThreads(config.xnnpackThreads.coerceIn(1, 4))
            }

            val session = env.createSession(modelFile.absolutePath, options)
            return OrtLoadedSession(
                env = env,
                session = session,
                activeProvider = selectedProvider,
                modelFileBytes = modelFile.length()
            )
        } catch (t: Throwable) {
            throw InferenceHostException(
                InferenceErrorCode.EXECUTION_PROVIDER_FAILED,
                "建立 ONNX Runtime Session 失敗（$selectedProvider）：${t.message}",
                t
            )
        } finally {
            try {
                options.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun hasNonNnapiVulkanOrGpuProvider(providers: EnumSet<OrtProvider>): Boolean {
        return providers.any { provider ->
            val name = provider.name
            name != "NNAPI" && (name.contains("VULKAN") || name.contains("GPU"))
        }
    }
}

private class OrtLoadedSession(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    override val activeProvider: ExecutionProviderType,
    private val modelFileBytes: Long
) : LoadedInferenceSession {

    override fun inspectMetadata(): ModelSessionMetadata {
        val inputs = session.inputInfo.map { (name, info) -> nodeInfoToSpec(name, info) }
        val outputs = session.outputInfo.map { (name, info) -> nodeInfoToSpec(name, info) }
        val runtime = Runtime.getRuntime()
        val heapBytes = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
        return ModelSessionMetadata(
            inputs = inputs,
            outputs = outputs,
            estimatedMemoryBytes = maxOf(modelFileBytes, heapBytes + modelFileBytes)
        )
    }

    override fun run(inputs: Map<String, InferenceTensorInput>): Map<String, InferenceTensorOutput> {
        val createdTensors = HashMap<String, OnnxTensor>(inputs.size)
        try {
            for ((name, tensorInput) in inputs) {
                val tensor = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(tensorInput.floatData),
                    tensorInput.shape
                )
                createdTensors[name] = tensor
            }

            session.run(createdTensors).use { result ->
                val outMap = LinkedHashMap<String, InferenceTensorOutput>()
                for (entry in result) {
                    val outName = entry.key
                    val onnxTensor = entry.value as? OnnxTensor ?: continue
                    val info = onnxTensor.info
                    val floatBuffer = onnxTensor.floatBuffer ?: continue
                    val dup = floatBuffer.duplicate()
                    dup.rewind()
                    val arr = FloatArray(dup.remaining())
                    dup.get(arr)
                    outMap[outName] = InferenceTensorOutput(
                        name = outName,
                        shape = info.shape,
                        floatData = arr
                    )
                }
                return outMap
            }
        } finally {
            for (tensor in createdTensors.values) {
                try {
                    tensor.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun close() {
        try {
            session.close()
        } catch (_: Throwable) {
        }
    }

    private fun nodeInfoToSpec(name: String, nodeInfo: NodeInfo): TensorSpec {
        val tensorInfo = nodeInfo.info as? TensorInfo
            ?: return TensorSpec(name = name, dataType = TensorDataType.UNKNOWN, shape = longArrayOf())
        val mappedType = when (tensorInfo.type) {
            OnnxJavaType.FLOAT -> TensorDataType.FLOAT32
            OnnxJavaType.FLOAT16 -> TensorDataType.FLOAT16
            OnnxJavaType.UINT8 -> TensorDataType.UINT8
            OnnxJavaType.INT8 -> TensorDataType.INT8
            OnnxJavaType.INT64 -> TensorDataType.INT64
            else -> TensorDataType.UNKNOWN
        }
        return TensorSpec(
            name = name,
            dataType = mappedType,
            shape = tensorInfo.shape.copyOf()
        )
    }
}
