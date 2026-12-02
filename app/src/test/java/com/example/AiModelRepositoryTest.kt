package com.example

import com.example.logic.ai.AiEngineMode
import com.example.logic.ai.AiModelRepository
import com.example.logic.ai.AiModelTier
import com.example.logic.ai.ModelDownloadState
import com.example.logic.ai.ModelErrorCode
import com.example.logic.ai.ModelsManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.BufferedSource
import okio.buffer
import okio.source
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AiModelRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val baseUrl = "https://models.pixelmeasure.test"

    @Volatile
    private var manifestJsonResponse: String = "{}"

    @Volatile
    private var weightPayloadBytes: ByteArray = ByteArray(0)

    @Volatile
    private var weightServeMode: WeightServeMode = WeightServeMode.NORMAL

    private val weightRequestCount = AtomicInteger(0)

    private enum class WeightServeMode {
        NORMAL,
        TRUNCATE_FIRST_ATTEMPT_THEN_RANGE,
        ALWAYS_FAIL_503,
        SLOW_FOR_CANCEL
    }

    private fun buildTestHttpClient(): OkHttpClient {
        val interceptor = Interceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            when (path) {
                "/models_manifest.json" -> {
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(manifestJsonResponse.toResponseBody("application/json".toMediaType()))
                        .build()
                }

                "/weights/model.onnx" -> {
                    val attempt = weightRequestCount.incrementAndGet()
                    val payload = weightPayloadBytes
                    when (weightServeMode) {
                        WeightServeMode.ALWAYS_FAIL_503 -> {
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(503)
                                .message("Service Unavailable")
                                .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                                .build()
                        }

                        WeightServeMode.TRUNCATE_FIRST_ATTEMPT_THEN_RANGE -> {
                            if (attempt == 1) {
                                val half = payload.size / 2
                                val failingStream = object : InputStream() {
                                    private var pos = 0
                                    override fun read(): Int {
                                        val b = ByteArray(1)
                                        val n = read(b, 0, 1)
                                        return if (n == -1) -1 else b[0].toInt() and 0xFF
                                    }

                                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                                        if (pos >= half) {
                                            throw IOException("Simulated mid-stream connection drop")
                                        }
                                        val toCopy = minOf(len, half - pos)
                                        System.arraycopy(payload, pos, b, off, toCopy)
                                        pos += toCopy
                                        return toCopy
                                    }
                                }
                                Response.Builder()
                                    .request(request)
                                    .protocol(Protocol.HTTP_1_1)
                                    .code(200)
                                    .message("OK")
                                    .body(streamResponseBody(failingStream, payload.size.toLong()))
                                    .build()
                            } else {
                                buildRangeOrFullResponse(request, payload)
                            }
                        }

                        WeightServeMode.SLOW_FOR_CANCEL -> {
                            val slowStream = object : InputStream() {
                                private var pos = 0
                                override fun read(): Int {
                                    val b = ByteArray(1)
                                    val n = read(b, 0, 1)
                                    return if (n == -1) -1 else b[0].toInt() and 0xFF
                                }

                                override fun read(b: ByteArray, off: Int, len: Int): Int {
                                    if (pos >= payload.size) return -1
                                    try {
                                        Thread.sleep(60)
                                    } catch (ie: InterruptedException) {
                                        throw IOException("Interrupted", ie)
                                    }
                                    val toCopy = minOf(len, 1024, payload.size - pos)
                                    System.arraycopy(payload, pos, b, off, toCopy)
                                    pos += toCopy
                                    return toCopy
                                }
                            }
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(streamResponseBody(slowStream, payload.size.toLong()))
                                .build()
                        }

                        WeightServeMode.NORMAL -> buildRangeOrFullResponse(request, payload)
                    }
                }

                else -> {
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body(ByteArray(0).toResponseBody(null))
                        .build()
                }
            }
        }
        return OkHttpClient.Builder().addInterceptor(interceptor).build()
    }

    private fun buildRangeOrFullResponse(request: okhttp3.Request, payload: ByteArray): Response {
        val rangeHeader = request.header("Range")
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val start = rangeHeader.removePrefix("bytes=").substringBefore('-').toInt()
            if (start >= payload.size) {
                return Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(416)
                    .message("Range Not Satisfiable")
                    .body(ByteArray(0).toResponseBody(null))
                    .build()
            }
            val slice = payload.copyOfRange(start, payload.size)
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(payload.toResponseBody("application/octet-stream".toMediaType()))
            .build()
    }

    private fun streamResponseBody(stream: InputStream, length: Long): ResponseBody {
        val source: BufferedSource = stream.source().buffer()
        return object : ResponseBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = length
            override fun source() = source
        }
    }

    @Test
    fun `root models_manifest json template parses cleanly with all mandatory fields`() {
        val templateFile = listOf(
            File("models_manifest.json"),
            File("../models_manifest.json")
        ).firstOrNull { it.exists() }
        assertNotNull("models_manifest.json template should exist at project root", templateFile)

        val json = Json { ignoreUnknownKeys = true }
        val manifest = json.decodeFromString(ModelsManifest.serializer(), templateFile!!.readText())

        assertTrue(manifest.manifestVersion >= 1)
        assertTrue(manifest.models.any { it.tier == AiModelTier.LIGHT_FAST })
        assertTrue(manifest.models.any { it.tier == AiModelTier.PRECISION_HEAVY })

        val hexRegex = Regex("^[0-9a-fA-F]{64}$")
        for (entry in manifest.models) {
            assertTrue(entry.modelId.isNotBlank())
            assertTrue(entry.version.isNotBlank())
            assertTrue(entry.downloadUrl.startsWith("https://"))
            assertTrue("sha256 must be 64 hex chars", hexRegex.matches(entry.sha256))
            assertTrue(entry.sizeBytes > 0L)
            assertTrue(entry.minAppVersion > 0)
        }
    }

    @Test
    fun `remote version update sets hasUpdate badge without silently overwriting active model`() = runBlocking {
        val v1Bytes = ByteArray(128 * 1024) { (it % 251).toByte() }
        val v1Sha = sha256Hex(v1Bytes)
        weightPayloadBytes = v1Bytes
        manifestJsonResponse = buildSingleModelManifestJson(
            modelId = "yolo11n_seg_int8",
            version = "1.0.0",
            sha256 = v1Sha,
            sizeBytes = v1Bytes.size.toLong()
        )

        val repoDir = tempFolder.newFolder("models_update_test")
        val repo = createRepo(repoDir, availableBytes = 1024L * 1024L * 1024L)

        assertTrue(repo.refreshManifest().isSuccess)
        val installRes = repo.downloadOrUpdateModel("yolo11n_seg_int8")
        assertTrue(installRes.isSuccess)
        assertEquals(AiEngineMode.LIGHT_FAST, repo.selectEngineMode(AiEngineMode.LIGHT_FAST))

        val installedFile = repo.getInstalledModelFile("yolo11n_seg_int8")!!
        assertArrayEquals(v1Bytes, installedFile.readBytes())
        assertFalse(repo.state.value.hasAnyUpdateAvailable)

        // Publish v1.1.0 on remote server
        val v2Bytes = ByteArray(140 * 1024) { ((it * 7) % 251).toByte() }
        val v2Sha = sha256Hex(v2Bytes)
        weightPayloadBytes = v2Bytes
        manifestJsonResponse = buildSingleModelManifestJson(
            modelId = "yolo11n_seg_int8",
            version = "1.1.0",
            sha256 = v2Sha,
            sizeBytes = v2Bytes.size.toLong()
        )

        assertTrue(repo.refreshManifest().isSuccess)
        val itemAfterRefresh = repo.state.value.models["yolo11n_seg_int8"]!!
        assertTrue("hasUpdate badge must become true", itemAfterRefresh.hasUpdate)
        assertTrue(repo.state.value.hasAnyUpdateAvailable)
        val readyState = itemAfterRefresh.downloadState as ModelDownloadState.Ready
        assertEquals("1.0.0", readyState.installedVersion)
        assertEquals("1.1.0", readyState.remoteVersion)
        assertTrue(readyState.hasUpdate)
        // Active model on disk MUST NOT be overwritten during manifest refresh!
        assertArrayEquals(v1Bytes, installedFile.readBytes())
        assertEquals(AiEngineMode.LIGHT_FAST, repo.state.value.activeEngineMode)

        // Manual user update downloads v1.1.0
        val updateRes = repo.downloadOrUpdateModel("yolo11n_seg_int8")
        assertTrue(updateRes.isSuccess)
        assertArrayEquals(v2Bytes, repo.getInstalledModelFile("yolo11n_seg_int8")!!.readBytes())
        assertFalse(repo.state.value.models["yolo11n_seg_int8"]!!.hasUpdate)
    }

    @Test
    fun `insufficient StatFs space blocks download before any HTTP weight request`() = runBlocking {
        val bytes = ByteArray(100 * 1024) { 1 }
        manifestJsonResponse = buildSingleModelManifestJson(
            modelId = "yolo11n_seg_int8",
            version = "1.0.0",
            sha256 = sha256Hex(bytes),
            sizeBytes = bytes.size.toLong()
        )

        val repoDir = tempFolder.newFolder("models_low_space")
        val required = AiModelRepository.requiredStorageBytes(bytes.size.toLong())
        val repo = createRepo(repoDir, availableBytes = required - 1024L)
        weightRequestCount.set(0)

        assertTrue(repo.refreshManifest().isSuccess)
        val res = repo.downloadOrUpdateModel("yolo11n_seg_int8")

        assertTrue(res.isFailure)
        assertEquals(0, weightRequestCount.get())
        val err = repo.state.value.models["yolo11n_seg_int8"]!!.downloadState as ModelDownloadState.Error
        assertEquals(ModelErrorCode.INSUFFICIENT_STORAGE, err.errorCode)
    }

    @Test
    fun `Range resume completes interrupted transfer cleanly and retry exhaustion cleans partial file`() = runBlocking {
        val bytes = ByteArray(160 * 1024) { ((it * 13 + 3) % 256).toByte() }
        weightPayloadBytes = bytes
        manifestJsonResponse = buildSingleModelManifestJson(
            modelId = "yolo11n_seg_int8",
            version = "1.0.0",
            sha256 = sha256Hex(bytes),
            sizeBytes = bytes.size.toLong()
        )

        // Part A: mid-stream drop on attempt 1 resumes via Range 206 on attempt 2
        val repoDirA = tempFolder.newFolder("models_resume_ok")
        val repoA = createRepo(repoDirA, availableBytes = 500L * 1024L * 1024L)
        weightServeMode = WeightServeMode.TRUNCATE_FIRST_ATTEMPT_THEN_RANGE
        weightRequestCount.set(0)
        assertTrue(repoA.refreshManifest().isSuccess)

        val okRes = repoA.downloadOrUpdateModel("yolo11n_seg_int8")
        assertTrue(okRes.isSuccess)
        assertEquals(2, weightRequestCount.get())
        assertArrayEquals(bytes, repoA.getInstalledModelFile("yolo11n_seg_int8")!!.readBytes())
        assertFalse(File(repoDirA, "yolo11n_seg_int8.onnx.part").exists())

        // Part B: 4 consecutive failures exhaust 3 retries and delete .part
        val repoDirB = tempFolder.newFolder("models_retry_fail")
        val repoB = createRepo(repoDirB, availableBytes = 500L * 1024L * 1024L)
        val preExistingPart = File(repoDirB, "yolo11n_seg_int8.onnx.part")
        preExistingPart.writeBytes(ByteArray(2048) { 9 })
        weightServeMode = WeightServeMode.ALWAYS_FAIL_503
        weightRequestCount.set(0)
        assertTrue(repoB.refreshManifest().isSuccess)

        val failRes = repoB.downloadOrUpdateModel("yolo11n_seg_int8")
        assertTrue(failRes.isFailure)
        assertEquals(4, weightRequestCount.get()) // 1 initial + 3 retries
        assertFalse("partial .part file must be cleaned up on retry exhaustion", preExistingPart.exists())
        val err = repoB.state.value.models["yolo11n_seg_int8"]!!.downloadState as ModelDownloadState.Error
        assertEquals(ModelErrorCode.NETWORK_RETRY_EXHAUSTED, err.errorCode)
    }

    @Test
    fun `cancelling active download removes partial staging file`() = runBlocking {
        val bytes = ByteArray(256 * 1024) { 7 }
        weightPayloadBytes = bytes
        weightServeMode = WeightServeMode.SLOW_FOR_CANCEL
        manifestJsonResponse = buildSingleModelManifestJson(
            modelId = "yolo11n_seg_int8",
            version = "1.0.0",
            sha256 = sha256Hex(bytes),
            sizeBytes = bytes.size.toLong()
        )

        val repoDir = tempFolder.newFolder("models_cancel")
        val repo = createRepo(repoDir, availableBytes = 500L * 1024L * 1024L)
        assertTrue(repo.refreshManifest().isSuccess)

        val started = CountDownLatch(1)
        val job = launch(Dispatchers.Default) {
            started.countDown()
            try {
                repo.downloadOrUpdateModel("yolo11n_seg_int8")
            } catch (_: CancellationException) {
            }
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        Thread.sleep(160)
        repo.cancelDownload("yolo11n_seg_int8")
        job.join()

        assertFalse(File(repoDir, "yolo11n_seg_int8.onnx.part").exists())
        assertNull(repo.getInstalledModelFile("yolo11n_seg_int8"))
    }

    @Test
    fun `SHA-256 mismatch deletes tampered file and falls back to GEOMETRIC_FALLBACK`() = runBlocking {
        val validBytes = ByteArray(96 * 1024) { 3 }
        weightPayloadBytes = validBytes
        weightServeMode = WeightServeMode.NORMAL
        manifestJsonResponse = buildSingleModelManifestJson(
            modelId = "yolo11n_seg_int8",
            version = "1.0.0",
            sha256 = sha256Hex(validBytes),
            sizeBytes = validBytes.size.toLong()
        )
        val repoDir = tempFolder.newFolder("models_tamper")
        val repo = createRepo(repoDir, availableBytes = 500L * 1024L * 1024L)
        assertTrue(repo.refreshManifest().isSuccess)
        assertTrue(repo.downloadOrUpdateModel("yolo11n_seg_int8").isSuccess)
        assertEquals(AiEngineMode.LIGHT_FAST, repo.selectEngineMode(AiEngineMode.LIGHT_FAST))

        val cleanV2Bytes = ByteArray(96 * 1024) { 4 }
        val tamperedV2Bytes = ByteArray(96 * 1024) { 5 }
        weightPayloadBytes = tamperedV2Bytes
        manifestJsonResponse = buildSingleModelManifestJson(
            modelId = "yolo11n_seg_int8",
            version = "1.1.0",
            sha256 = sha256Hex(cleanV2Bytes),
            sizeBytes = cleanV2Bytes.size.toLong()
        )

        assertTrue(repo.refreshManifest().isSuccess)
        val updateResult = repo.downloadOrUpdateModel("yolo11n_seg_int8")

        assertTrue(updateResult.isFailure)
        assertFalse(File(repoDir, "yolo11n_seg_int8.onnx.part").exists())
        assertEquals(AiEngineMode.GEOMETRIC_FALLBACK, repo.state.value.activeEngineMode)
        assertNotNull(repo.state.value.fallbackBannerMessage)
        val err = repo.state.value.models["yolo11n_seg_int8"]!!.downloadState as ModelDownloadState.Error
        assertEquals(ModelErrorCode.SHA256_MISMATCH, err.errorCode)
    }

    @Test
    fun `rejects insecure http URLs in production mode and rejects executable artifact extensions`() = runBlocking {
        val repoDir = tempFolder.newFolder("models_security")
        val prodRepo = AiModelRepository(
            modelsRootDir = repoDir,
            currentAppVersionCode = 3,
            availableBytesProvider = { 1024L * 1024L * 1024L },
            callFactory = buildTestHttpClient(),
            initialManifestUrl = "http://insecure.example.com/models_manifest.json",
            allowCleartextForTests = false
        )
        val resInsecure = prodRepo.refreshManifest()
        assertTrue(resInsecure.isFailure)

        manifestJsonResponse = """
            {
              "manifest_version": 1,
              "models": [
                {
                  "model_id": "bad_dex_model",
                  "tier": "LIGHT_FAST",
                  "version": "1.0.0",
                  "download_url": "$baseUrl/weights/payload.dex",
                  "sha256": "${"a".repeat(64)}",
                  "size_bytes": 1024,
                  "min_app_version": 1
                }
              ]
            }
        """.trimIndent()
        val testRepo = createRepo(repoDir, availableBytes = 1024L * 1024L * 1024L)
        assertTrue(testRepo.refreshManifest().isSuccess)
        val dlRes = testRepo.downloadOrUpdateModel("bad_dex_model")
        assertTrue(dlRes.isFailure)
        val err = testRepo.state.value.models["bad_dex_model"]!!.downloadState as ModelDownloadState.Error
        assertEquals(ModelErrorCode.UNSUPPORTED_ARTIFACT, err.errorCode)
    }

    @Test
    fun `quietIfMissing suppresses fallback banner on startup while explicit switch reports banner`() = runBlocking {
        val repoDir = tempFolder.newFolder("models_quiet_switch")
        val repo = createRepo(repoDir, availableBytes = 1024L * 1024L * 1024L)

        val startupMode = repo.selectEngineMode(AiEngineMode.LIGHT_FAST, quietIfMissing = true)
        assertEquals(AiEngineMode.GEOMETRIC_FALLBACK, startupMode)
        assertNull(repo.state.value.fallbackBannerMessage)

        val userMode = repo.selectEngineMode(AiEngineMode.LIGHT_FAST, quietIfMissing = false)
        assertEquals(AiEngineMode.GEOMETRIC_FALLBACK, userMode)
        assertNotNull(repo.state.value.fallbackBannerMessage)
    }

    @Test
    fun `cancelAllDownloads aborts active download and deletes partial staging files`() = runBlocking {
        val bytes = ByteArray(256 * 1024) { 11 }
        weightPayloadBytes = bytes
        weightServeMode = WeightServeMode.SLOW_FOR_CANCEL
        manifestJsonResponse = buildSingleModelManifestJson(
            modelId = "yolo11n_seg_int8",
            version = "1.0.0",
            sha256 = sha256Hex(bytes),
            sizeBytes = bytes.size.toLong()
        )

        val repoDir = tempFolder.newFolder("models_cancel_all")
        val repo = createRepo(repoDir, availableBytes = 500L * 1024L * 1024L)
        assertTrue(repo.refreshManifest().isSuccess)

        val started = CountDownLatch(1)
        val job = launch(Dispatchers.Default) {
            started.countDown()
            try {
                repo.downloadOrUpdateModel("yolo11n_seg_int8")
            } catch (_: CancellationException) {
            }
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        Thread.sleep(160)
        repo.cancelAllDownloads()
        job.join()

        assertFalse(File(repoDir, "yolo11n_seg_int8.onnx.part").exists())
        assertNull(repo.getInstalledModelFile("yolo11n_seg_int8"))
    }

    private fun createRepo(dir: File, availableBytes: Long): AiModelRepository {
        return AiModelRepository(
            modelsRootDir = dir,
            currentAppVersionCode = 3,
            availableBytesProvider = { availableBytes },
            callFactory = buildTestHttpClient(),
            initialManifestUrl = "$baseUrl/models_manifest.json",
            allowCleartextForTests = false,
            retryBackoffMs = longArrayOf(10L, 20L, 40L),
            delayFn = { }
        )
    }

    private fun buildSingleModelManifestJson(
        modelId: String,
        version: String,
        sha256: String,
        sizeBytes: Long,
        minAppVersion: Int = 3
    ): String {
        return """
            {
              "manifest_version": 1,
              "models": [
                {
                  "model_id": "$modelId",
                  "tier": "LIGHT_FAST",
                  "version": "$version",
                  "download_url": "$baseUrl/weights/model.onnx",
                  "sha256": "$sha256",
                  "size_bytes": $sizeBytes,
                  "min_app_version": $minAppVersion
                }
              ]
            }
        """.trimIndent()
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xFF) }
    }
}
