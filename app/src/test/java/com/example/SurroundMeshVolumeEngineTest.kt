package com.example

import com.example.logic.ar.SurroundCameraHelper
import com.example.logic.ar.SurroundKeyframe
import com.example.logic.ar.SurroundMeshVolumeEngine
import com.example.logic.ar.SurroundVolumeErrorCode
import com.example.logic.ar.SurroundVolumePhase
import com.example.ui.viewmodel.Point3D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class SurroundMeshVolumeEngineTest {

    private fun generateBoxSurfacePoints(
        centerX: Double,
        baseY: Double,
        centerZ: Double,
        sizeX: Double,
        sizeY: Double,
        sizeZ: Double,
        samplesPerAxis: Int = 7
    ): List<Point3D> {
        val pts = mutableListOf<Point3D>()
        val hx = sizeX * 0.5
        val hz = sizeZ * 0.5
        for (ix in 0 until samplesPerAxis) {
            val x = centerX - hx + sizeX * ix / (samplesPerAxis - 1)
            for (iy in 0 until samplesPerAxis) {
                val y = baseY + sizeY * iy / (samplesPerAxis - 1)
                for (iz in 0 until samplesPerAxis) {
                    val z = centerZ - hz + sizeZ * iz / (samplesPerAxis - 1)
                    if (ix == 0 || ix == samplesPerAxis - 1 ||
                        iy == 0 || iy == samplesPerAxis - 1 ||
                        iz == 0 || iz == samplesPerAxis - 1
                    ) {
                        pts.add(Point3D(x, y, z))
                    }
                }
            }
        }
        return pts
    }

    private fun renderSyntheticBoxKeyframe(
        id: String,
        camAngleDeg: Double,
        camDist: Double,
        camHeight: Double,
        centerX: Double,
        baseY: Double,
        centerZ: Double,
        sizeX: Double,
        sizeY: Double,
        sizeZ: Double,
        depthPoints: List<Point3D>,
        width: Int = 160,
        height: Int = 120
    ): SurroundKeyframe {
        val rad = Math.toRadians(camAngleDeg)
        val eye = Point3D(
            x = centerX + camDist * cos(rad),
            y = baseY + camHeight,
            z = centerZ + camDist * sin(rad)
        )
        val lookAt = Point3D(centerX, baseY + sizeY * 0.5, centerZ)
        val (view, proj) = SurroundCameraHelper.buildViewAndProjectionMatrices(
            eye = eye,
            lookAt = lookAt,
            fovYDeg = 55.0,
            width = width,
            height = height
        )

        val mask = FloatArray(width * height)
        val hx = sizeX * 0.5
        val hz = sizeZ * 0.5
        for (py in 0 until height) {
            for (px in 0 until width) {
                val ray = SurroundCameraHelper.pixelToWorldRay(
                    px + 0.5, py + 0.5, view, proj, width, height
                ) ?: continue
                if (rayIntersectsAabb(
                        ray.first, ray.second,
                        centerX - hx, baseY, centerZ - hz,
                        centerX + hx, baseY + sizeY, centerZ + hz
                    )
                ) {
                    mask[py * width + px] = 1.0f
                }
            }
        }

        return SurroundKeyframe(
            id = id,
            cameraPosition = eye,
            viewMatrix = view,
            projectionMatrix = proj,
            imageWidth = width,
            imageHeight = height,
            foregroundMask = mask,
            maskThreshold = 0.5f,
            depthPointsWorld = depthPoints
        )
    }

    private fun rayIntersectsAabb(
        orig: Point3D,
        dir: Point3D,
        minX: Double, minY: Double, minZ: Double,
        maxX: Double, maxY: Double, maxZ: Double
    ): Boolean {
        var tmin = 0.0
        var tmax = 100.0

        val axes = arrayOf(
            Triple(orig.x, dir.x, minX to maxX),
            Triple(orig.y, dir.y, minY to maxY),
            Triple(orig.z, dir.z, minZ to maxZ)
        )
        for ((o, d, bounds) in axes) {
            if (kotlin.math.abs(d) < 1e-9) {
                if (o < bounds.first || o > bounds.second) return false
            } else {
                var t1 = (bounds.first - o) / d
                var t2 = (bounds.second - o) / d
                if (t1 > t2) {
                    val tmp = t1; t1 = t2; t2 = tmp
                }
                tmin = kotlin.math.max(tmin, t1)
                tmax = kotlin.math.min(tmax, t2)
                if (tmin > tmax) return false
            }
        }
        return tmax > 0.05
    }

    @Test
    fun adaptiveSmallAndLargeObjectsReconstructWatertightPositiveVolumes() {
        // 1. Small 10 cm cube (0.10 x 0.10 x 0.10 = 0.001 m^3)
        val smallEngine = SurroundMeshVolumeEngine()
        val smallCenter = Point3D(0.0, 0.0, -1.0)
        smallEngine.lockCenterAnchor(
            anchor = smallCenter,
            supportingPlaneSamples = listOf(
                Point3D(-0.5, 0.0, -1.5),
                Point3D(0.5, 0.0, -1.5),
                Point3D(0.5, 0.0, -0.5),
                Point3D(-0.5, 0.0, -0.5)
            )
        )
        val smallPoints = generateBoxSurfacePoints(0.0, 0.0, -1.0, 0.10, 0.10, 0.10)
        val angles = listOf(0.0, 60.0, 120.0, 180.0, 240.0, 300.0)
        for ((idx, ang) in angles.withIndex()) {
            val status = smallEngine.addKeyframe(
                renderSyntheticBoxKeyframe(
                    id = "s_$idx",
                    camAngleDeg = ang,
                    camDist = 0.45,
                    camHeight = 0.18,
                    centerX = 0.0, baseY = 0.0, centerZ = -1.0,
                    sizeX = 0.10, sizeY = 0.10, sizeZ = 0.10,
                    depthPoints = smallPoints
                )
            )
            assertTrue(status.accepted)
        }
        val smallResult = smallEngine.reconstructVolume()
        assertTrue("Small cube failed: ${smallResult.message}", smallResult.success)
        assertEquals(SurroundVolumePhase.PHASE_1_VOXEL_CARVING, smallResult.phase)
        assertTrue(smallResult.isWatertight)
        assertTrue(smallResult.triangleCount > 0)
        val smallBounds = smallResult.adaptiveBounds!!
        assertEquals(48, smallBounds.gridResolution)
        assertEquals(1.15, smallBounds.spanU / smallBounds.rawWidthU, 1e-3)
        assertTrue("Small span should adapt tightly (< 0.2m): ${smallBounds.spanU}", smallBounds.spanU < 0.2)
        assertEquals(0.0010, smallResult.volumeCubicMeters, 0.0005)

        // 2. Large 1.0 x 0.8 x 0.9 m crate (0.72 m^3)
        val largeEngine = SurroundMeshVolumeEngine()
        val largeCenter = Point3D(0.0, 0.0, -2.5)
        largeEngine.lockCenterAnchor(anchor = largeCenter)
        val largePoints = generateBoxSurfacePoints(0.0, 0.0, -2.5, 1.0, 0.8, 0.9)
        for ((idx, ang) in angles.withIndex()) {
            val status = largeEngine.addKeyframe(
                renderSyntheticBoxKeyframe(
                    id = "l_$idx",
                    camAngleDeg = ang,
                    camDist = 2.6,
                    camHeight = 1.2,
                    centerX = 0.0, baseY = 0.0, centerZ = -2.5,
                    sizeX = 1.0, sizeY = 0.8, sizeZ = 0.9,
                    depthPoints = largePoints
                )
            )
            assertTrue(status.accepted)
        }
        val largeResult = largeEngine.reconstructVolume()
        assertTrue("Large crate failed: ${largeResult.message}", largeResult.success)
        assertTrue(largeResult.isWatertight)
        val largeBounds = largeResult.adaptiveBounds!!
        assertTrue("Large span should expand with object (> 1.1m): ${largeBounds.spanU}", largeBounds.spanU > 1.1)
        assertEquals(1.15, largeBounds.spanU / largeBounds.rawWidthU, 1e-3)
        assertEquals(0.72, largeResult.volumeCubicMeters, 0.25)
    }

    @Test
    fun subPlaneNoiseIsTruncatedAgainstRansacSupportingPlane() {
        val engine = SurroundMeshVolumeEngine()
        val tableSamples = listOf(
            Point3D(-0.8, 0.5, -1.8),
            Point3D(0.8, 0.5, -1.8),
            Point3D(0.8, 0.5, -0.2),
            Point3D(-0.8, 0.5, -0.2),
            Point3D(0.0, 0.5, -1.0),
            Point3D(0.2, 0.9, -1.0) // 1 outlier above table should be rejected by RANSAC
        )
        engine.lockCenterAnchor(anchor = Point3D(0.0, 0.5, -1.0), supportingPlaneSamples = tableSamples)

        val validObjPoints = generateBoxSurfacePoints(0.0, 0.5, -1.0, 0.30, 0.25, 0.30)
        val noisyPoints = validObjPoints + listOf(
            Point3D(0.0, 0.30, -1.0),
            Point3D(0.05, 0.20, -1.05),
            Point3D(-0.05, 0.10, -0.95)
        )

        val angles = listOf(0.0, 72.0, 144.0, 216.0, 288.0)
        for ((idx, ang) in angles.withIndex()) {
            engine.addKeyframe(
                renderSyntheticBoxKeyframe(
                    id = "n_$idx",
                    camAngleDeg = ang,
                    camDist = 1.0,
                    camHeight = 0.4,
                    centerX = 0.0, baseY = 0.5, centerZ = -1.0,
                    sizeX = 0.30, sizeY = 0.25, sizeZ = 0.30,
                    depthPoints = noisyPoints
                )
            )
        }

        val result = engine.reconstructVolume()
        assertTrue(result.success)
        assertTrue(result.truncatedSubPlaneVoxelCount > 0)
        assertEquals(0.0, result.adaptiveBounds!!.minH, 1e-6)
        assertTrue(result.wireframeCorners.all { it.y >= 0.499 })
    }

    @Test
    fun guardrailsBlockBadFramesAndRecoverCleanlyWhenTrackingResumes() {
        val engine = SurroundMeshVolumeEngine()
        val anchor = Point3D(0.0, 0.0, -1.2)
        val objPts = generateBoxSurfacePoints(0.0, 0.0, -1.2, 0.2, 0.2, 0.2)

        // Frame without anchor locked
        val noAnchorStatus = engine.addKeyframe(
            renderSyntheticBoxKeyframe(
                id = "x", camAngleDeg = 0.0, camDist = 0.9, camHeight = 0.3,
                centerX = 0.0, baseY = 0.0, centerZ = -1.2,
                sizeX = 0.2, sizeY = 0.2, sizeZ = 0.2, depthPoints = objPts
            )
        )
        assertFalse(noAnchorStatus.accepted)
        assertEquals(SurroundVolumeErrorCode.ANCHOR_NOT_LOCKED, noAnchorStatus.errorCode)

        engine.lockCenterAnchor(anchor)

        // Add 2 valid frames
        assertTrue(
            engine.addKeyframe(
                renderSyntheticBoxKeyframe(
                    id = "k0", camAngleDeg = 10.0, camDist = 0.9, camHeight = 0.3,
                    centerX = 0.0, baseY = 0.0, centerZ = -1.2,
                    sizeX = 0.2, sizeY = 0.2, sizeZ = 0.2, depthPoints = objPts
                )
            ).accepted
        )
        assertTrue(
            engine.addKeyframe(
                renderSyntheticBoxKeyframe(
                    id = "k1", camAngleDeg = 60.0, camDist = 0.9, camHeight = 0.3,
                    centerX = 0.0, baseY = 0.0, centerZ = -1.2,
                    sizeX = 0.2, sizeY = 0.2, sizeZ = 0.2, depthPoints = objPts
                )
            ).accepted
        )

        // Insufficient frames check
        val tooFew = engine.reconstructVolume()
        assertFalse(tooFew.success)
        assertEquals(SurroundVolumeErrorCode.INSUFFICIENT_FRAMES, tooFew.errorCode)

        // Tracking unstable rejected but preserves 2 frames
        val trackingLost = engine.addKeyframe(
            renderSyntheticBoxKeyframe(
                id = "bad_track", camAngleDeg = 120.0, camDist = 0.9, camHeight = 0.3,
                centerX = 0.0, baseY = 0.0, centerZ = -1.2,
                sizeX = 0.2, sizeY = 0.2, sizeZ = 0.2, depthPoints = objPts
            ).copy(isTrackingNormal = false)
        )
        assertFalse(trackingLost.accepted)
        assertEquals(SurroundVolumeErrorCode.TRACKING_UNSTABLE, trackingLost.errorCode)
        assertEquals(2, trackingLost.frameCount)

        // Low light rejected
        val lowLight = engine.addKeyframe(
            renderSyntheticBoxKeyframe(
                id = "dark", camAngleDeg = 120.0, camDist = 0.9, camHeight = 0.3,
                centerX = 0.0, baseY = 0.0, centerZ = -1.2,
                sizeX = 0.2, sizeY = 0.2, sizeZ = 0.2, depthPoints = objPts
            ).copy(lightIntensity = 0.05f)
        )
        assertFalse(lowLight.accepted)
        assertEquals(SurroundVolumeErrorCode.LOW_LIGHT_LOCK, lowLight.errorCode)

        // Excessive drift rejected
        val drifted = engine.addKeyframe(
            renderSyntheticBoxKeyframe(
                id = "drift", camAngleDeg = 120.0, camDist = 0.9, camHeight = 0.3,
                centerX = 0.0, baseY = 0.0, centerZ = -1.2,
                sizeX = 0.2, sizeY = 0.2, sizeZ = 0.2, depthPoints = objPts
            ).copy(anchorDriftMeters = 0.09)
        )
        assertFalse(drifted.accepted)
        assertEquals(SurroundVolumeErrorCode.EXCESSIVE_POSE_DRIFT, drifted.errorCode)

        // Add 2 more clustered frames (< 150 deg span) -> INSUFFICIENT_ANGULAR_SPAN
        assertTrue(
            engine.addKeyframe(
                renderSyntheticBoxKeyframe(
                    id = "k2", camAngleDeg = 100.0, camDist = 0.9, camHeight = 0.3,
                    centerX = 0.0, baseY = 0.0, centerZ = -1.2,
                    sizeX = 0.2, sizeY = 0.2, sizeZ = 0.2, depthPoints = objPts
                )
            ).accepted
        )
        assertTrue(
            engine.addKeyframe(
                renderSyntheticBoxKeyframe(
                    id = "k3", camAngleDeg = 140.0, camDist = 0.9, camHeight = 0.3,
                    centerX = 0.0, baseY = 0.0, centerZ = -1.2,
                    sizeX = 0.2, sizeY = 0.2, sizeZ = 0.2, depthPoints = objPts
                )
            ).accepted
        )
        assertFalse(engine.currentState().isTrackingBlocked)
        val narrowSpan = engine.reconstructVolume()
        assertFalse(narrowSpan.success)
        assertEquals(SurroundVolumeErrorCode.INSUFFICIENT_ANGULAR_SPAN, narrowSpan.errorCode)
        assertTrue(narrowSpan.missingSectors.isNotEmpty())

        // Resume & cover remaining sectors up to 15 frames -> capped at 12 keyframes
        for (i in 0 until 11) {
            val ang = 180.0 + i * 15.0
            assertTrue(
                engine.addKeyframe(
                    renderSyntheticBoxKeyframe(
                        id = "extra_$i", camAngleDeg = ang, camDist = 0.9, camHeight = 0.3,
                        centerX = 0.0, baseY = 0.0, centerZ = -1.2,
                        sizeX = 0.2, sizeY = 0.2, sizeZ = 0.2, depthPoints = objPts
                    )
                ).accepted
            )
        }
        assertEquals(12, engine.capturedKeyframes().size)
        val recoveredResult = engine.reconstructVolume()
        assertTrue(recoveredResult.success)
        assertTrue(recoveredResult.angularSpanDeg >= 150.0)
    }

    @Test
    fun nonFiniteInputsAreSafelyRejectedWithoutCorruptingState() {
        val engine = SurroundMeshVolumeEngine()

        // Non-finite anchor should fail safely without locking
        val badAnchorState = engine.lockCenterAnchor(Point3D(Double.NaN, 0.0, -1.0))
        assertTrue(badAnchorState.isTrackingBlocked)
        assertEquals(SurroundVolumeErrorCode.ANCHOR_NOT_LOCKED, badAnchorState.blockingErrorCode)
        assertEquals(null, badAnchorState.centerAnchor)

        // Lock valid anchor
        val validAnchor = Point3D(0.0, 0.0, -1.2)
        val lockedState = engine.lockCenterAnchor(validAnchor)
        assertFalse(lockedState.isTrackingBlocked)
        assertEquals(validAnchor, lockedState.centerAnchor)

        val objPts = generateBoxSurfacePoints(0.0, 0.0, -1.2, 0.2, 0.2, 0.2)
        val baseKf = renderSyntheticBoxKeyframe(
            id = "kf_valid", camAngleDeg = 0.0, camDist = 0.9, camHeight = 0.3,
            centerX = 0.0, baseY = 0.0, centerZ = -1.2,
            sizeX = 0.2, sizeY = 0.2, sizeZ = 0.2, depthPoints = objPts
        )

        // Non-finite camera position -> TRACKING_UNSTABLE
        val badCamStatus = engine.addKeyframe(
            baseKf.copy(cameraPosition = Point3D(Double.POSITIVE_INFINITY, 0.3, -1.2))
        )
        assertFalse(badCamStatus.accepted)
        assertEquals(SurroundVolumeErrorCode.TRACKING_UNSTABLE, badCamStatus.errorCode)
        assertEquals(0, badCamStatus.frameCount)

        // Non-finite light intensity -> LOW_LIGHT_LOCK
        val badLightStatus = engine.addKeyframe(
            baseKf.copy(lightIntensity = Float.NaN)
        )
        assertFalse(badLightStatus.accepted)
        assertEquals(SurroundVolumeErrorCode.LOW_LIGHT_LOCK, badLightStatus.errorCode)
        assertEquals(0, badLightStatus.frameCount)
    }

    @Test
    fun concurrentAccessDoesNotThrowOrCorruptEngineState() {
        val engine = SurroundMeshVolumeEngine()
        val anchor = Point3D(0.0, 0.0, -1.2)
        val objPts = generateBoxSurfacePoints(0.0, 0.0, -1.2, 0.25, 0.25, 0.25)
        engine.lockCenterAnchor(anchor)

        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val writerThread = Thread {
            runCatching {
                val angles = listOf(0.0, 45.0, 90.0, 135.0, 180.0, 225.0, 270.0, 315.0)
                for (round in 0 until 20) {
                    val ang = angles[round % angles.size]
                    engine.addKeyframe(
                        renderSyntheticBoxKeyframe(
                            id = "c_$round",
                            camAngleDeg = ang,
                            camDist = 0.95,
                            camHeight = 0.35,
                            centerX = 0.0,
                            baseY = 0.0,
                            centerZ = -1.2,
                            sizeX = 0.25,
                            sizeY = 0.25,
                            sizeZ = 0.25,
                            depthPoints = objPts
                        )
                    )
                    if (round == 10) {
                        engine.reconstructVolume(scaleCalibrationFactor = Double.NaN)
                    }
                }
            }.onFailure { errors.add(it) }
        }
        val readerThread = Thread {
            runCatching {
                for (i in 0 until 40) {
                    val st = engine.currentState()
                    assertTrue(st.frameCount in 0..SurroundMeshVolumeEngine.MAX_KEYFRAMES)
                    engine.capturedKeyframes()
                    Thread.sleep(2)
                }
            }.onFailure { errors.add(it) }
        }
        writerThread.start()
        readerThread.start()
        writerThread.join(10_000)
        readerThread.join(10_000)

        assertTrue("Unexpected concurrency error: $errors", errors.isEmpty())
    }
}
