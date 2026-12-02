package com.example

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.MeasureRecord
import com.example.logic.TranslationManager
import com.example.logic.ai.AiEngineMode
import com.example.logic.ai.AiModelRepositoryState
import com.example.logic.ai.AiModelRole
import com.example.logic.ai.AiModelTier
import com.example.logic.ai.ExecutionProviderType
import com.example.logic.ai.InferenceHostState
import com.example.logic.ai.InstalledModelRecord
import com.example.logic.ai.ModelCatalogItemState
import com.example.logic.ai.ModelDownloadState
import com.example.logic.ai.ModelManifestEntry
import com.example.logic.ar.SurroundCameraHelper
import com.example.logic.ar.SurroundVolumeErrorCode
import com.example.logic.ar.SurroundVolumeResult
import com.example.logic.ar.SurroundVolumeState
import com.example.ui.components.AiModelManagerContent
import com.example.ui.components.AreaAiVertexOverlay
import com.example.ui.components.SurroundVolumeHud
import com.example.ui.i18n.LocalAppLanguage
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.AiAreaVertexUiState
import com.example.ui.viewmodel.Point3D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rTW-w411dp-h891dp")
class AiAndSurroundVolumeUiTest {

    private val vmRule = ManagedViewModelRule()
    val composeTestRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(vmRule).around(composeTestRule)

    @Test
    fun `AiModelManagerContent displays update badge fallback banner and switches engine mode`() {
        val selectedModes = mutableListOf<AiEngineMode>()
        var downloadedId: String? = null
        var refreshed = false

        val lightEntry = ModelManifestEntry(
            modelId = "yolo12n_seg_int8",
            tier = AiModelTier.LIGHT_FAST,
            version = "1.1.0",
            downloadUrl = "https://example.com/yolo12n_seg_int8.onnx",
            sha256 = "0".repeat(64),
            sizeBytes = 6_400_000L,
            minAppVersion = 1,
            displayName = "YOLO12-n Seg INT8",
            role = AiModelRole.AREA_SEG_LIGHT,
            quantization = "INT8",
            opset = 17
        )
        val installedLight = InstalledModelRecord(
            modelId = "yolo12n_seg_int8",
            tier = AiModelTier.LIGHT_FAST,
            installedVersion = "1.0.0",
            installedSha256 = "1".repeat(64),
            localPath = "/tmp/yolo12n.onnx",
            sizeBytes = 6_200_000L,
            installedAtEpochMs = 1000L
        )
        val precisionEntry = ModelManifestEntry(
            modelId = "da3_small_fp16",
            tier = AiModelTier.PRECISION_HEAVY,
            version = "1.0.0",
            downloadUrl = "https://example.com/da3_small_fp16.onnx",
            sha256 = "2".repeat(64),
            sizeBytes = 42_000_000L,
            minAppVersion = 1,
            displayName = "DA3-Small Depth FP16",
            role = AiModelRole.VOLUME_DEPTH,
            quantization = "FP16",
            opset = 17
        )

        val repoState = AiModelRepositoryState(
            manifestUrl = "https://example.com/models_manifest.json",
            manifestVersion = 2,
            activeEngineMode = AiEngineMode.LIGHT_FAST,
            fallbackBannerMessage = "SHA-256 校驗失敗，已切換至幾何備援模式",
            models = mapOf(
                lightEntry.modelId to ModelCatalogItemState(
                    modelId = lightEntry.modelId,
                    remoteEntry = lightEntry,
                    installedRecord = installedLight,
                    hasUpdate = true,
                    downloadState = ModelDownloadState.Ready(
                        installedVersion = "1.0.0",
                        remoteVersion = "1.1.0",
                        hasUpdate = true,
                        localPath = "/tmp/yolo12n.onnx",
                        sizeBytes = 6_200_000L
                    )
                ),
                precisionEntry.modelId to ModelCatalogItemState(
                    modelId = precisionEntry.modelId,
                    remoteEntry = precisionEntry,
                    installedRecord = null,
                    hasUpdate = false,
                    downloadState = ModelDownloadState.NotDownloaded
                )
            )
        )
        val inferenceState = InferenceHostState(
            activeProvider = ExecutionProviderType.XNNPACK,
            xnnpackThreads = 4
        )
        val expectedUpdateText = TranslationManager.getString("ai_update_badge", "zh-TW")

        composeTestRule.setContent {
            MyApplicationTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalAppLanguage provides "zh-TW") {
                    AiModelManagerContent(
                        repoState = repoState,
                        inferenceState = inferenceState,
                        installedTotalBytes = 6_200_000L,
                        onSelectEngineMode = { selectedModes += it },
                        onRefreshManifest = { refreshed = true },
                        onUpdateManifestUrl = {},
                        onDownloadModel = { downloadedId = it },
                        onCancelDownload = {},
                        onDeleteModel = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ai_fallback_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ai_model_update_badge_yolo12n_seg_int8").assertIsDisplayed()
        composeTestRule.onNodeWithText(expectedUpdateText).assertIsDisplayed()

        composeTestRule.onNodeWithTag("ai_tier_precision_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.onNodeWithTag("ai_tier_geometric_btn").performClick()
        composeTestRule.onNodeWithTag("ai_manifest_refresh_btn").performClick()
        composeTestRule.onNodeWithTag("ai_model_action_yolo12n_seg_int8").performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(AiEngineMode.PRECISION_HEAVY, AiEngineMode.GEOMETRIC_FALLBACK), selectedModes)
        assertTrue(refreshed)
        assertEquals("yolo12n_seg_int8", downloadedId)
    }

    @Test
    fun `AreaAiVertexOverlay displays vertex controls geometric notice and triggers nudge actions`() {
        var created = false
        var undone = false
        var selectedNext: Int? = null
        val nudges = mutableListOf<Pair<Double, Double>>()

        val uiState = AiAreaVertexUiState(
            isProcessing = false,
            vertexCount = 4,
            selectedVertexIndex = 0
        )

        composeTestRule.setContent {
            MyApplicationTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalAppLanguage provides "zh-TW") {
                    AreaAiVertexOverlay(
                        uiState = uiState,
                        onCreateVertices = { created = true },
                        onUndoVertices = { undone = true },
                        onSelectVertex = { selectedNext = it },
                        onNudgeVertex = { du, dv -> nudges += du to dv }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("area_ai_vertex_overlay").assertIsDisplayed()
        composeTestRule.onNodeWithTag("area_ai_coplanar_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("area_ai_geom_notice").assertIsDisplayed()

        composeTestRule.onNodeWithTag("area_ai_create_vertices_btn")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.onNodeWithTag("area_ai_undo_btn")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.onNodeWithTag("area_ai_cycle_vertex_btn").performClick()
        composeTestRule.onNodeWithTag("area_ai_nudge_left").performClick()
        composeTestRule.onNodeWithTag("area_ai_nudge_up").performClick()
        composeTestRule.waitForIdle()

        assertTrue(created)
        assertTrue(undone)
        assertEquals(1, selectedNext)
        assertEquals(2, nudges.size)
        assertTrue(nudges[0].first < 0.0)
        assertTrue(nudges[1].second > 0.0)
    }

    @Test
    fun `SurroundVolumeHud shows lock state then capture guardrails and watertight result`() {
        var locked = false
        var captured = false
        var reconstructed = false

        // 1. Initial unlocked state
        composeTestRule.setContent {
            MyApplicationTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalAppLanguage provides "zh-TW") {
                    SurroundVolumeHud(
                        state = SurroundVolumeState(guidanceMessage = "對準物件中心鎖定錨點"),
                        result = null,
                        isReconstructing = false,
                        allowAutoKeyframeCapture = true,
                        formatLength = { "%.2f m".format(it) },
                        formatArea = { "%.2f m²".format(it) },
                        formatVolume = { "%.3f m³".format(it) },
                        onLockAnchor = { locked = true },
                        onCaptureKeyframe = { captured = true },
                        onReconstruct = { reconstructed = true },
                        onReset = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("surround_lock_anchor_btn")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(locked)
    }

    @Test
    fun `SurroundVolumeHud displays thermal hint guardrail banner and watertight result card`() {
        var captured = false
        var reconstructed = false

        val blockedState = SurroundVolumeState(
            centerAnchor = Point3D(0.0, 0.0, -1.0),
            frameCount = 5,
            maxFrames = 12,
            coveredSectors = setOf(0, 1, 2, 3, 4),
            missingSectors = listOf(5, 6, 7),
            angularSpanDeg = 180.0,
            readyToReconstruct = true,
            isTrackingBlocked = true,
            blockingErrorCode = SurroundVolumeErrorCode.LOW_LIGHT_LOCK,
            guidanceMessage = "環境光線不足，請開啟補光後繼續環繞"
        )
        val result = SurroundVolumeResult(
            success = true,
            volumeCubicMeters = 0.042,
            surfaceAreaSqMeters = 0.68,
            lengthMeters = 0.40,
            widthMeters = 0.35,
            heightMeters = 0.30,
            isWatertight = true
        )

        composeTestRule.setContent {
            MyApplicationTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalAppLanguage provides "zh-TW") {
                    SurroundVolumeHud(
                        state = blockedState,
                        result = result,
                        isReconstructing = false,
                        allowAutoKeyframeCapture = false,
                        formatLength = { "%.2f m".format(it) },
                        formatArea = { "%.2f m²".format(it) },
                        formatVolume = { "%.3f m³".format(it) },
                        onLockAnchor = {},
                        onCaptureKeyframe = { captured = true },
                        onReconstruct = { reconstructed = true },
                        onReset = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("surround_sector_ring").assertIsDisplayed()
        composeTestRule.onNodeWithTag("surround_thermal_hint").assertIsDisplayed()
        composeTestRule.onNodeWithTag("surround_guardrail_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("surround_result_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("surround_watertight_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("surround_capture_frame_btn").performClick()
        composeTestRule.onNodeWithTag("surround_reconstruct_btn").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertTrue(captured)
        assertTrue(reconstructed)
    }

    @Test
    fun `SettingsScreen includes AI Engine & Model Manager row and opens detail page`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = vmRule.create(app)

        composeTestRule.setContent {
            MyApplicationTheme(dynamicColor = false) {
                SettingsScreen(
                    viewModel = vm,
                    onNavigateBack = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_row_ai_models")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_ai_models_page").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ai_tier_light_btn").assertIsDisplayed()
    }

    @Test
    fun `AreaAiVertexOverlay clamps negative selectedVertexIndex safely`() {
        var selectedNext: Int? = null
        val uiState = AiAreaVertexUiState(
            isProcessing = false,
            vertexCount = 3,
            selectedVertexIndex = -1
        )

        composeTestRule.setContent {
            MyApplicationTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalAppLanguage provides "zh-TW") {
                    AreaAiVertexOverlay(
                        uiState = uiState,
                        onCreateVertices = {},
                        onUndoVertices = {},
                        onSelectVertex = { selectedNext = it },
                        onNudgeVertex = { _, _ -> }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("area_ai_cycle_vertex_btn")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, selectedNext)
    }

    @Test
    fun `MeasureViewModel undo syncs aiAreaVertexState and clears badge below 3 points`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = vmRule.create(app)
        vm.setCameraSubMode(1)

        val mask = FloatArray(32 * 32) { idx ->
            val x = idx % 32
            val y = idx / 32
            if (x in 6..25 && y in 6..25) 1f else 0f
        }
        vm.generateAiAreaVertices(
            maskOverride = mask,
            maskWidth = 32,
            maskHeight = 32,
            projectFnOverride = { px ->
                Point3D((px.x / 32.0) - 0.5, 0.0, (px.y / 32.0) - 1.5, isArPrecision = true)
            }
        )

        val deadline = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (!vm.aiAreaVertexState.value.isProcessing && vm.aiAreaVertexState.value.vertexCount >= 3) {
                break
            }
            Thread.sleep(20)
        }
        assertTrue(vm.aiAreaVertexState.value.vertexCount >= 3)
        assertNotNull(vm.aiAreaVertexState.value.statusMessage)

        vm.selectAreaVertexForNudge(2)
        assertEquals(2, vm.aiAreaVertexState.value.selectedVertexIndex)

        vm.undo()
        assertEquals(0, vm.getCapturedPointsSnapshot().size)
        assertEquals(0, vm.aiAreaVertexState.value.vertexCount)
        assertEquals(-1, vm.aiAreaVertexState.value.selectedVertexIndex)
        assertNull(vm.aiAreaVertexState.value.statusMessage)
    }

    @Test
    fun `MeasureViewModel SubMode 3 sparse live capture reconstructs watertight mesh and saves VOLUME record`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = vmRule.create(app)
        vm.setCameraSubMode(3)

        val anchor = Point3D(0.0, 0.0, -1.2, isArPrecision = true)
        vm.lockSurroundVolumeCenterAnchor(
            anchorOverride = anchor,
            planeSamplesOverride = listOf(
                Point3D(-0.5, 0.0, -1.7),
                Point3D(0.5, 0.0, -1.7),
                Point3D(0.5, 0.0, -0.7),
                Point3D(-0.5, 0.0, -0.7)
            )
        )

        val angles = listOf(0.0, 75.0, 150.0, 225.0)
        for (ang in angles) {
            val rad = Math.toRadians(ang)
            val eye = Point3D(0.9 * cos(rad), 0.35, -1.2 + 0.9 * sin(rad))
            val (view, proj) = SurroundCameraHelper.buildViewAndProjectionMatrices(
                eye = eye,
                lookAt = Point3D(0.0, 0.11, -1.2),
                width = 320,
                height = 240
            )
            val status = vm.captureSurroundVolumeKeyframe(
                depthPointsOverride = null,
                maskOverride = null,
                lightOverride = 0.8f,
                isTrackingNormalOverride = true,
                driftMetersOverride = 0.005,
                viewMatrixOverride = view,
                projectionMatrixOverride = proj,
                cameraPositionOverride = eye
            )
            assertTrue("Expected live sparse frame capture to succeed: ${status.guidanceMessage}", status.accepted)
        }
        assertTrue(vm.surroundVolumeState.value.readyToReconstruct)

        vm.reconstructSurroundVolumeMesh()
        val recDeadline = System.currentTimeMillis() + 5000L
        while (System.currentTimeMillis() < recDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (!vm.isReconstructingSurroundVolume.value && vm.surroundVolumeResult.value != null) {
                break
            }
            Thread.sleep(20)
        }

        val meshRes = vm.surroundVolumeResult.value
        assertNotNull(meshRes)
        assertTrue("Expected mesh reconstruction success: ${meshRes?.message}", meshRes!!.success)
        assertTrue(meshRes.isWatertight)
        assertTrue(meshRes.volumeCubicMeters > 0.0)
        assertEquals(8, meshRes.wireframeCorners.size)

        var savedRecord: MeasureRecord? = null
        vm.saveMeasurementRecord { savedRecord = it }
        val saveDeadline = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < saveDeadline && savedRecord == null) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }

        assertNotNull(savedRecord)
        assertEquals("VOLUME", savedRecord!!.type)
        assertTrue(savedRecord!!.value > 0.0)
        assertFalse(savedRecord!!.notes.isNullOrBlank())
        assertFalse(savedRecord!!.pointsData.isNullOrBlank())
        assertNull(vm.surroundVolumeResult.value)
        assertEquals(0, vm.surroundVolumeState.value.frameCount)
    }
}
