package com.example.logic.ar

import com.example.ui.viewmodel.Point3D
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

object SurroundCameraHelper {

    /**
     * Builds column-major OpenGL/ARCore 4x4 `(viewMatrix, projectionMatrix)` matrices so
     * tests and camera frame captures match [ArMath.projectCoordsToScreen] identically.
     */
    fun buildViewAndProjectionMatrices(
        eye: Point3D,
        lookAt: Point3D,
        upX: Double = 0.0,
        upY: Double = 1.0,
        upZ: Double = 0.0,
        fovYDeg: Double = 60.0,
        width: Int = 640,
        height: Int = 480,
        near: Float = 0.05f,
        far: Float = 20.0f
    ): Pair<FloatArray, FloatArray> {
        var fx = lookAt.x - eye.x
        var fy = lookAt.y - eye.y
        var fz = lookAt.z - eye.z
        val fLen = sqrt(fx * fx + fy * fy + fz * fz).coerceAtLeast(1e-9)
        fx /= fLen; fy /= fLen; fz /= fLen

        // Side = normalize(f x up)
        var sx = fy * upZ - fz * upY
        var sy = fz * upX - fx * upZ
        var sz = fx * upY - fy * upX
        var sLen = sqrt(sx * sx + sy * sy + sz * sz)
        if (sLen < 1e-6) {
            sx = 1.0; sy = 0.0; sz = 0.0
            sLen = 1.0
        }
        sx /= sLen; sy /= sLen; sz /= sLen

        // True Up = s x f
        val ux = sy * fz - sz * fy
        val uy = sz * fx - sx * fz
        val uz = sx * fy - sy * fx

        val view = FloatArray(16)
        view[0] = sx.toFloat(); view[4] = sy.toFloat(); view[8] = sz.toFloat()
        view[1] = ux.toFloat(); view[5] = uy.toFloat(); view[9] = uz.toFloat()
        view[2] = (-fx).toFloat(); view[6] = (-fy).toFloat(); view[10] = (-fz).toFloat()
        view[12] = (-(sx * eye.x + sy * eye.y + sz * eye.z)).toFloat()
        view[13] = (-(ux * eye.x + uy * eye.y + uz * eye.z)).toFloat()
        view[14] = (fx * eye.x + fy * eye.y + fz * eye.z).toFloat()
        view[15] = 1f

        val aspect = (width.toDouble() / height.coerceAtLeast(1)).coerceAtLeast(0.1)
        val f = (1.0 / tan(Math.toRadians(fovYDeg) * 0.5)).toFloat()
        val proj = FloatArray(16)
        proj[0] = (f / aspect).toFloat()
        proj[5] = f
        proj[10] = (far + near) / (near - far)
        proj[11] = -1f
        proj[14] = (2f * far * near) / (near - far)
        return Pair(view, proj)
    }

    /**
     * Unprojects pixel `(px, py)` into a normalized world-space ray `(origin, direction)`.
     * Returns `Pair(origin, unitDir)` or `null` if matrices are singular.
     */
    fun pixelToWorldRay(
        px: Double,
        py: Double,
        viewMatrix: FloatArray,
        projectionMatrix: FloatArray,
        imageWidth: Int,
        imageHeight: Int
    ): Pair<Point3D, Point3D>? {
        if (!ArMath.isMatrixValid(viewMatrix) || !ArMath.isMatrixValid(projectionMatrix) ||
            imageWidth <= 0 || imageHeight <= 0
        ) {
            return null
        }

        // Camera origin in world space from R^T * (-t)
        val camX = -(viewMatrix[0] * viewMatrix[12] + viewMatrix[1] * viewMatrix[13] + viewMatrix[2] * viewMatrix[14]).toDouble()
        val camY = -(viewMatrix[4] * viewMatrix[12] + viewMatrix[5] * viewMatrix[13] + viewMatrix[6] * viewMatrix[14]).toDouble()
        val camZ = -(viewMatrix[8] * viewMatrix[12] + viewMatrix[9] * viewMatrix[13] + viewMatrix[10] * viewMatrix[14]).toDouble()

        val ndcX = (2.0 * px / imageWidth) - 1.0
        val ndcY = if (projectionMatrix[5] < 0f) {
            (2.0 * py / imageHeight) - 1.0
        } else {
            1.0 - (2.0 * py / imageHeight)
        }

        val projX = projectionMatrix[0].toDouble()
        val projY = abs(projectionMatrix[5].toDouble())
        if (abs(projX) < 1e-6 || projY < 1e-6) return null

        val vx = ndcX / projX
        val vy = ndcY / projY
        val vz = -1.0

        // World direction = R^T * (vx, vy, vz)
        val dx = viewMatrix[0] * vx + viewMatrix[1] * vy + viewMatrix[2] * vz
        val dy = viewMatrix[4] * vx + viewMatrix[5] * vy + viewMatrix[6] * vz
        val dz = viewMatrix[8] * vx + viewMatrix[9] * vy + viewMatrix[10] * vz
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (!len.isFinite() || len < 1e-9) return null

        return Pair(
            Point3D(camX, camY, camZ),
            Point3D(dx / len, dy / len, dz / len)
        )
    }
}

/**
 * Stateful Phase 1 capture & reconstruction controller for surround-view 3D mesh volume.
 * Locks a world center anchor + RANSAC supporting plane, tracks 8 x 45° azimuth sectors
 * (minimum 4 sectors & >= 150° span, up to 12 cached keyframes), enforces tracking/lighting/
 * pose-drift guardrails without losing valid keyframes, and executes adaptive `48³` carving.
 */
class SurroundMeshVolumeEngine(
    private val reconstructor: SurroundVolumeReconstructor = Phase1VoxelCarvingReconstructor()
) {

    companion object {
        const val SECTOR_COUNT = 8
        const val MAX_KEYFRAMES = 12
        const val MIN_REQUIRED_FRAMES = 4
        const val MIN_REQUIRED_SECTORS = 4
        const val MIN_ANGULAR_SPAN_DEG = 150.0
        const val MIN_LIGHT_INTENSITY = 0.15f
        const val MAX_ANCHOR_DRIFT_METERS = 0.045
    }

    private val stateLock = Any()
    private var centerAnchor: Point3D? = null
    private var supportingPlane: Plane3D? = null
    private var planeBasis: PlaneBasis3D? = null
    private val keyframes = mutableListOf<SurroundKeyframe>()
    private val keyframeAnglesDeg = mutableListOf<Double>()
    private val keyframeSectors = mutableListOf<Int>()

    private var currentState = SurroundVolumeState(
        guidanceMessage = "請對準物體中心底座點擊，鎖定世界錨點。"
    )

    fun currentState(): SurroundVolumeState = synchronized(stateLock) { currentState }

    fun capturedKeyframes(): List<SurroundKeyframe> = synchronized(stateLock) { keyframes.toList() }

    fun reset() = synchronized(stateLock) {
        centerAnchor = null
        supportingPlane = null
        planeBasis = null
        keyframes.clear()
        keyframeAnglesDeg.clear()
        keyframeSectors.clear()
        currentState = SurroundVolumeState(
            guidanceMessage = "請對準物體中心底座點擊，鎖定世界錨點。"
        )
    }

    /**
     * Locks the world center anchor and fits the supporting base plane using deterministic RANSAC.
     */
    fun lockCenterAnchor(
        anchor: Point3D,
        supportingPlaneSamples: List<Point3D> = emptyList(),
        planeOverride: Plane3D? = null
    ): SurroundVolumeState = synchronized(stateLock) {
        keyframes.clear()
        keyframeAnglesDeg.clear()
        keyframeSectors.clear()

        if (!anchor.x.isFinite() || !anchor.y.isFinite() || !anchor.z.isFinite()) {
            centerAnchor = null
            supportingPlane = null
            planeBasis = null
            currentState = SurroundVolumeState(
                isTrackingBlocked = true,
                blockingErrorCode = SurroundVolumeErrorCode.ANCHOR_NOT_LOCKED,
                guidanceMessage = "中心錨點座標無效，請重新對準物體底座。"
            )
            return currentState
        }

        val plane = planeOverride ?: fitSupportingPlaneRansac(
            groundSamples = supportingPlaneSamples,
            fallbackAnchor = anchor
        )
        val alignedAnchor = plane.projectPoint(anchor)
        centerAnchor = alignedAnchor
        supportingPlane = plane
        planeBasis = buildRightHandedBasis(plane)

        currentState = SurroundVolumeState(
            centerAnchor = alignedAnchor,
            supportingPlane = plane,
            frameCount = 0,
            maxFrames = MAX_KEYFRAMES,
            coveredSectors = emptySet(),
            missingSectors = (0 until SECTOR_COUNT).toList(),
            angularSpanDeg = 0.0,
            readyToReconstruct = false,
            isTrackingBlocked = false,
            blockingErrorCode = null,
            guidanceMessage = "中心錨點已鎖定，請繞行物體拍攝至少 4 個方位（跨度 >= 150°）。"
        )
        return currentState
    }

    /**
     * Validates tracking, lighting, and pose drift, updates sector coverage, and stores up to
     * [MAX_KEYFRAMES] surround viewpoints. Rejecting a bad frame preserves previously captured frames.
     */
    fun addKeyframe(keyframe: SurroundKeyframe): SurroundCaptureStatus = synchronized(stateLock) {
        val anchor = centerAnchor
        val plane = supportingPlane
        val basis = planeBasis
        if (anchor == null || plane == null || basis == null) {
            val status = SurroundCaptureStatus(
                accepted = false,
                frameCount = 0,
                coveredSectors = emptySet(),
                missingSectors = (0 until SECTOR_COUNT).toList(),
                angularSpanDeg = 0.0,
                readyToReconstruct = false,
                errorCode = SurroundVolumeErrorCode.ANCHOR_NOT_LOCKED,
                guidanceMessage = "尚未鎖定中心錨點，請先對準物體底座設定錨點。"
            )
            currentState = currentState.copy(
                isTrackingBlocked = true,
                blockingErrorCode = SurroundVolumeErrorCode.ANCHOR_NOT_LOCKED,
                guidanceMessage = status.guidanceMessage
            )
            return status
        }

        val camPos = keyframe.cameraPosition
        if (!keyframe.isTrackingNormal || !camPos.x.isFinite() || !camPos.y.isFinite() || !camPos.z.isFinite()) {
            return rejectWithGuardrail(
                errorCode = SurroundVolumeErrorCode.TRACKING_UNSTABLE,
                message = "AR 追蹤暫時失鎖，請放慢移動速度並對準周遭紋理後繼續補拍。"
            )
        }
        if (!keyframe.lightIntensity.isFinite() || keyframe.lightIntensity < MIN_LIGHT_INTENSITY) {
            return rejectWithGuardrail(
                errorCode = SurroundVolumeErrorCode.LOW_LIGHT_LOCK,
                message = "環境光線不足，請增加照明或開啟補光燈後再拍攝此角度。"
            )
        }
        if (!keyframe.anchorDriftMeters.isFinite() || keyframe.anchorDriftMeters > MAX_ANCHOR_DRIFT_METERS) {
            return rejectWithGuardrail(
                errorCode = SurroundVolumeErrorCode.EXCESSIVE_POSE_DRIFT,
                message = "偵測到世界錨點漂移超過 4.5 cm，請靠近並重新對準物體底座。"
            )
        }

        val angleDeg = computeAzimuthDeg(anchor, basis, keyframe.cameraPosition)
        val sector = (floor(angleDeg / (360.0 / SECTOR_COUNT)).toInt()).coerceIn(0, SECTOR_COUNT - 1)

        if (keyframes.size >= MAX_KEYFRAMES) {
            val replaceIdx = selectReplacementIndex(sector, angleDeg)
            keyframes[replaceIdx] = keyframe
            keyframeAnglesDeg[replaceIdx] = angleDeg
            keyframeSectors[replaceIdx] = sector
        } else {
            keyframes.add(keyframe)
            keyframeAnglesDeg.add(angleDeg)
            keyframeSectors.add(sector)
        }

        val covered = keyframeSectors.toSet()
        val missing = (0 until SECTOR_COUNT).filter { it !in covered }
        val spanDeg = computeAngularSpanDeg(keyframeAnglesDeg)
        val ready = keyframes.size >= MIN_REQUIRED_FRAMES &&
            covered.size >= MIN_REQUIRED_SECTORS &&
            spanDeg >= MIN_ANGULAR_SPAN_DEG

        val guidance = when {
            ready -> "已採樣 ${keyframes.size}/$MAX_KEYFRAMES 幀（跨度 ${spanDeg.toInt()}°），可建立封閉 3D 網格。"
            keyframes.size < MIN_REQUIRED_FRAMES ->
                "已記錄第 ${keyframes.size}/$MAX_KEYFRAMES 幀（扇區 ${sector + 1}），還需至少 ${MIN_REQUIRED_FRAMES - keyframes.size} 幀。"
            else ->
                "目前跨度 ${spanDeg.toInt()}°（需 >= ${MIN_ANGULAR_SPAN_DEG.toInt()}°），請移動至缺口扇區補拍。"
        }

        currentState = SurroundVolumeState(
            centerAnchor = anchor,
            supportingPlane = plane,
            frameCount = keyframes.size,
            maxFrames = MAX_KEYFRAMES,
            coveredSectors = covered,
            missingSectors = missing,
            angularSpanDeg = spanDeg,
            readyToReconstruct = ready,
            isTrackingBlocked = false,
            blockingErrorCode = null,
            guidanceMessage = guidance
        )

        return SurroundCaptureStatus(
            accepted = true,
            frameCount = keyframes.size,
            coveredSectors = covered,
            missingSectors = missing,
            angularSpanDeg = spanDeg,
            readyToReconstruct = ready,
            errorCode = null,
            guidanceMessage = guidance
        )
    }

    /**
     * Executes Phase 1 (or plugged-in Phase 2) watertight mesh reconstruction and volume integration.
     */
    fun reconstructVolume(scaleCalibrationFactor: Double = 1.0): SurroundVolumeResult {
        val snapshotAnchor: Point3D
        val snapshotPlane: Plane3D
        val snapshotKeyframes: List<SurroundKeyframe>
        val covered: Set<Int>
        val missing: List<Int>
        val spanDeg: Double

        synchronized(stateLock) {
            val anchor = centerAnchor
            val plane = supportingPlane
            if (anchor == null || plane == null) {
                return SurroundVolumeResult(
                    success = false,
                    phase = reconstructor.phase,
                    errorCode = SurroundVolumeErrorCode.ANCHOR_NOT_LOCKED,
                    message = "尚未鎖定中心錨點與支撐平面。"
                )
            }

            covered = keyframeSectors.toSet()
            missing = (0 until SECTOR_COUNT).filter { it !in covered }
            spanDeg = computeAngularSpanDeg(keyframeAnglesDeg)

            if (keyframes.size < MIN_REQUIRED_FRAMES) {
                return SurroundVolumeResult(
                    success = false,
                    phase = reconstructor.phase,
                    angularSpanDeg = spanDeg,
                    coveredSectors = covered,
                    missingSectors = missing,
                    errorCode = SurroundVolumeErrorCode.INSUFFICIENT_FRAMES,
                    message = "關鍵幀不足（${keyframes.size}/$MIN_REQUIRED_FRAMES 幀），請繞行補拍更多視角。"
                )
            }

            if (covered.size < MIN_REQUIRED_SECTORS || spanDeg < MIN_ANGULAR_SPAN_DEG) {
                return SurroundVolumeResult(
                    success = false,
                    phase = reconstructor.phase,
                    angularSpanDeg = spanDeg,
                    coveredSectors = covered,
                    missingSectors = missing,
                    errorCode = SurroundVolumeErrorCode.INSUFFICIENT_ANGULAR_SPAN,
                    message = "拍攝視角跨度僅 ${spanDeg.toInt()}°（需涵蓋至少 4 個扇區且 >= 150°），請補拍缺口方位。"
                )
            }

            snapshotAnchor = anchor
            snapshotPlane = plane
            snapshotKeyframes = keyframes.toList()
        }

        val safeScale = if (scaleCalibrationFactor.isFinite() && scaleCalibrationFactor > 0.0) {
            scaleCalibrationFactor
        } else {
            1.0
        }

        val result = reconstructor.reconstruct(
            centerAnchor = snapshotAnchor,
            supportingPlane = snapshotPlane,
            keyframes = snapshotKeyframes,
            scaleCalibrationFactor = safeScale
        )

        return result.copy(
            angularSpanDeg = spanDeg,
            coveredSectors = covered,
            missingSectors = missing
        )
    }

    private fun rejectWithGuardrail(
        errorCode: SurroundVolumeErrorCode,
        message: String
    ): SurroundCaptureStatus {
        val covered = keyframeSectors.toSet()
        val missing = (0 until SECTOR_COUNT).filter { it !in covered }
        val spanDeg = computeAngularSpanDeg(keyframeAnglesDeg)
        val ready = keyframes.size >= MIN_REQUIRED_FRAMES &&
            covered.size >= MIN_REQUIRED_SECTORS &&
            spanDeg >= MIN_ANGULAR_SPAN_DEG

        currentState = currentState.copy(
            isTrackingBlocked = true,
            blockingErrorCode = errorCode,
            guidanceMessage = message
        )
        return SurroundCaptureStatus(
            accepted = false,
            frameCount = keyframes.size,
            coveredSectors = covered,
            missingSectors = missing,
            angularSpanDeg = spanDeg,
            readyToReconstruct = ready,
            errorCode = errorCode,
            guidanceMessage = message
        )
    }

    private fun selectReplacementIndex(targetSector: Int, targetAngleDeg: Double): Int {
        // Prefer replacing the nearest-angle frame inside the same sector first.
        var bestIdx = -1
        var bestDiff = Double.POSITIVE_INFINITY
        for (i in keyframeSectors.indices) {
            if (keyframeSectors[i] == targetSector) {
                val diff = angularDistanceDeg(keyframeAnglesDeg[i], targetAngleDeg)
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestIdx = i
                }
            }
        }
        if (bestIdx >= 0) return bestIdx

        // Otherwise replace a frame from the most over-represented sector (preserving diversity).
        val counts = IntArray(SECTOR_COUNT)
        for (s in keyframeSectors) counts[s]++
        var maxSector = 0
        for (s in 1 until SECTOR_COUNT) {
            if (counts[s] > counts[maxSector]) maxSector = s
        }
        return keyframeSectors.indexOfFirst { it == maxSector }.coerceAtLeast(0)
    }

    private fun computeAzimuthDeg(
        anchor: Point3D,
        basis: PlaneBasis3D,
        cameraPosition: Point3D
    ): Double {
        val dx = cameraPosition.x - anchor.x
        val dy = cameraPosition.y - anchor.y
        val dz = cameraPosition.z - anchor.z
        val u = dx * basis.ux + dy * basis.uy + dz * basis.uz
        val w = dx * basis.wx + dy * basis.wy + dz * basis.wz
        var deg = Math.toDegrees(atan2(w, u))
        if (deg < 0.0) deg += 360.0
        return deg % 360.0
    }

    private fun computeAngularSpanDeg(anglesDeg: List<Double>): Double {
        if (anglesDeg.size <= 1) return 0.0
        val sorted = anglesDeg.sorted()
        var maxGap = 0.0
        for (i in 0 until sorted.lastIndex) {
            val gap = sorted[i + 1] - sorted[i]
            if (gap > maxGap) maxGap = gap
        }
        val wrapGap = 360.0 - (sorted.last() - sorted.first())
        if (wrapGap > maxGap) maxGap = wrapGap
        return (360.0 - maxGap).coerceIn(0.0, 360.0)
    }

    private fun angularDistanceDeg(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return min(d, 360.0 - d)
    }

    /**
     * Fits a supporting plane from noisy ground/table samples using deterministic RANSAC
     * followed by TLS refinement over inliers.
     */
    fun fitSupportingPlaneRansac(
        groundSamples: List<Point3D>,
        fallbackAnchor: Point3D,
        inlierThresholdMeters: Double = 0.015
    ): Plane3D {
        val finite = groundSamples.filter { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }
        if (finite.size < 3) {
            return Plane3D(fallbackAnchor.x, fallbackAnchor.y, fallbackAnchor.z, 0.0, 1.0, 0.0)
        }

        val step = max(1, finite.size / 14)
        var bestInliers = emptyList<Point3D>()
        var bestPlane: Plane3D? = null

        var i = 0
        while (i < finite.size - 2) {
            var j = i + step
            while (j < finite.size - 1) {
                var k = j + step
                while (k < finite.size) {
                    val p0 = finite[i]
                    val p1 = finite[j]
                    val p2 = finite[k]
                    val ax = p1.x - p0.x; val ay = p1.y - p0.y; val az = p1.z - p0.z
                    val bx = p2.x - p0.x; val by = p2.y - p0.y; val bz = p2.z - p0.z
                    var nx = ay * bz - az * by
                    var ny = az * bx - ax * bz
                    var nz = ax * by - ay * bx
                    val len = sqrt(nx * nx + ny * ny + nz * nz)
                    if (len > 1e-6) {
                        nx /= len; ny /= len; nz /= len
                        if (ny < 0.0) {
                            nx = -nx; ny = -ny; nz = -nz
                        }
                        val candidate = Plane3D(p0.x, p0.y, p0.z, nx, ny, nz)
                        val inliers = finite.filter { abs(candidate.signedDistance(it)) <= inlierThresholdMeters }
                        if (inliers.size > bestInliers.size) {
                            bestInliers = inliers
                            bestPlane = candidate
                        }
                    }
                    k += step
                }
                j += step
            }
            i += step
        }

        val refined = if (bestInliers.size >= 3) {
            AreaAiVertexProcessor.fitBestFitPlane3D(bestInliers) ?: bestPlane
        } else {
            bestPlane
        } ?: return Plane3D(fallbackAnchor.x, fallbackAnchor.y, fallbackAnchor.z, 0.0, 1.0, 0.0)

        val oriented = if (refined.ny < 0.0 || (abs(refined.ny) < 1e-6 && refined.nz < 0.0)) {
            refined.copy(nx = -refined.nx, ny = -refined.ny, nz = -refined.nz)
        } else {
            refined
        }
        val anchorOnPlane = oriented.projectPoint(fallbackAnchor)
        return oriented.copy(px = anchorOnPlane.x, py = anchorOnPlane.y, pz = anchorOnPlane.z)
    }
}

internal data class PlaneBasis3D(
    val origin: Point3D,
    val ux: Double, val uy: Double, val uz: Double,
    val nx: Double, val ny: Double, val nz: Double,
    val wx: Double, val wy: Double, val wz: Double
) {
    fun toLocal(p: Point3D): Triple<Double, Double, Double> {
        val dx = p.x - origin.x
        val dy = p.y - origin.y
        val dz = p.z - origin.z
        return Triple(
            dx * ux + dy * uy + dz * uz,
            dx * nx + dy * ny + dz * nz,
            dx * wx + dy * wy + dz * wz
        )
    }

    fun toWorld(u: Double, h: Double, w: Double): Point3D {
        return Point3D(
            x = origin.x + u * ux + h * nx + w * wx,
            y = origin.y + u * uy + h * ny + w * wy,
            z = origin.z + u * uz + h * nz + w * wz,
            isArPrecision = true
        )
    }
}

internal fun buildRightHandedBasis(plane: Plane3D): PlaneBasis3D {
    val nLen = sqrt(plane.nx * plane.nx + plane.ny * plane.ny + plane.nz * plane.nz).coerceAtLeast(1e-9)
    val nx = plane.nx / nLen
    val ny = plane.ny / nLen
    val nz = plane.nz / nLen

    val (refX, refY, refZ) = if (abs(nx) < 0.9) Triple(1.0, 0.0, 0.0) else Triple(0.0, 0.0, 1.0)
    val dot = refX * nx + refY * ny + refZ * nz
    var ux = refX - dot * nx
    var uy = refY - dot * ny
    var uz = refZ - dot * nz
    val uLen = sqrt(ux * ux + uy * uy + uz * uz).coerceAtLeast(1e-9)
    ux /= uLen; uy /= uLen; uz /= uLen

    // Right-handed basis (U, N, W) where W = U x N -> U x N = W, N x W = U, W x U = N
    val wx = uy * nz - uz * ny
    val wy = uz * nx - ux * nz
    val wz = ux * ny - uy * nx

    return PlaneBasis3D(
        origin = Point3D(plane.px, plane.py, plane.pz, isArPrecision = true),
        ux = ux, uy = uy, uz = uz,
        nx = nx, ny = ny, nz = nz,
        wx = wx, wy = wy, wz = wz
    )
}

/**
 * Phase 1 MVP Reconstructor:
 * - Dynamically computes object-local 3-axis bounding box from captured rays/depth points and
 *   expands each dimension by +15% safety margin (`AdaptiveVoxelBounds`).
 * - Truncates sub-plane points (`h < 0`) against the RANSAC supporting plane and closes bottom gaps.
 * - Carves a `48 x 48 x 48` voxel grid across all keyframes, keeps the largest 6-connected
 *   component, builds an outward-CCW boundary triangle mesh, verifies watertightness, and integrates
 *   signed volume using the Divergence Theorem.
 */
class Phase1VoxelCarvingReconstructor(
    private val gridResolution: Int = DEFAULT_GRID_RESOLUTION,
    private val safetyMarginRatio: Double = DEFAULT_SAFETY_MARGIN_RATIO
) : SurroundVolumeReconstructor {

    companion object {
        const val DEFAULT_GRID_RESOLUTION = 48
        const val DEFAULT_SAFETY_MARGIN_RATIO = 0.15
        const val MIN_SPAN_METERS = 0.04
        const val MAX_SPAN_METERS = 6.0
        const val MIN_OCCUPIED_VOXELS = 8
    }

    override val phase: SurroundVolumePhase = SurroundVolumePhase.PHASE_1_VOXEL_CARVING

    override fun reconstruct(
        centerAnchor: Point3D,
        supportingPlane: Plane3D,
        keyframes: List<SurroundKeyframe>,
        scaleCalibrationFactor: Double
    ): SurroundVolumeResult {
        val anchorOnPlane = supportingPlane.projectPoint(centerAnchor)
        val alignedPlane = supportingPlane.copy(
            px = anchorOnPlane.x,
            py = anchorOnPlane.y,
            pz = anchorOnPlane.z
        )
        val basis = buildRightHandedBasis(alignedPlane)

        // 1. Collect object envelope & count sub-plane noise points
        var subPlaneNoiseCount = 0
        var minU = Double.POSITIVE_INFINITY
        var maxU = Double.NEGATIVE_INFINITY
        var minV = Double.POSITIVE_INFINITY
        var maxV = Double.NEGATIVE_INFINITY
        var maxH = 0.0
        var validSampleCount = 0

        for (kf in keyframes) {
            for (pt in kf.depthPointsWorld) {
                if (!pt.x.isFinite() || !pt.y.isFinite() || !pt.z.isFinite()) continue
                val (u, h, v) = basis.toLocal(pt)
                if (hypot(u, v) > 3.5) continue
                if (h < -0.005) {
                    subPlaneNoiseCount++
                    if (h < -0.015) continue
                }
                if (h > 4.5) continue
                val clampedH = h.coerceAtLeast(0.0)
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
                if (clampedH > maxH) maxH = clampedH
                validSampleCount++
            }
        }

        // If depth points are absent, infer 3D envelope from foreground silhouette rays around anchor.
        if (validSampleCount < 4) {
            for (kf in keyframes) {
                val mask = kf.foregroundMask ?: continue
                if (mask.size < kf.imageWidth * kf.imageHeight) continue
                var pMinX = kf.imageWidth
                var pMaxX = -1
                var pMinY = kf.imageHeight
                var pMaxY = -1
                for (py in 0 until kf.imageHeight) {
                    val rowOffset = py * kf.imageWidth
                    for (px in 0 until kf.imageWidth) {
                        val valPx = mask[rowOffset + px]
                        if (valPx.isFinite() && valPx >= kf.maskThreshold) {
                            if (px < pMinX) pMinX = px
                            if (px > pMaxX) pMaxX = px
                            if (py < pMinY) pMinY = py
                            if (py > pMaxY) pMaxY = py
                        }
                    }
                }
                if (pMaxX < pMinX || pMaxY < pMinY) continue
                val samplePixels = listOf(
                    pMinX.toDouble() to (pMinY + pMaxY) * 0.5,
                    pMaxX.toDouble() to (pMinY + pMaxY) * 0.5,
                    (pMinX + pMaxX) * 0.5 to pMinY.toDouble(),
                    (pMinX + pMaxX) * 0.5 to pMaxY.toDouble()
                )
                val camDirX = anchorOnPlane.x - kf.cameraPosition.x
                val camDirY = anchorOnPlane.y - kf.cameraPosition.y
                val camDirZ = anchorOnPlane.z - kf.cameraPosition.z
                val camPlane = Plane3D(anchorOnPlane.x, anchorOnPlane.y, anchorOnPlane.z, camDirX, camDirY, camDirZ)
                for ((sx, sy) in samplePixels) {
                    val ray = SurroundCameraHelper.pixelToWorldRay(
                        sx, sy, kf.viewMatrix, kf.projectionMatrix, kf.imageWidth, kf.imageHeight
                    ) ?: continue
                    val hit = DoubleArray(4)
                    if (ArMath.rayPlaneIntersection(
                            ray.first.x, ray.first.y, ray.first.z,
                            ray.second.x, ray.second.y, ray.second.z,
                            camPlane.px, camPlane.py, camPlane.pz,
                            camPlane.nx, camPlane.ny, camPlane.nz,
                            minCosIncidence = 0.05,
                            minT = 0.05,
                            maxT = 10.0,
                            outHitXYZT = hit
                        )
                    ) {
                        val (u, h, v) = basis.toLocal(Point3D(hit[0], hit[1], hit[2]))
                        if (hypot(u, v) <= 3.5 && h in -0.02..4.5) {
                            val clampedH = h.coerceAtLeast(0.0)
                            if (u < minU) minU = u
                            if (u > maxU) maxU = u
                            if (v < minV) minV = v
                            if (v > maxV) maxV = v
                            if (clampedH > maxH) maxH = clampedH
                            validSampleCount++
                        }
                    }
                }
            }
        }

        if (validSampleCount < 3 || !minU.isFinite() || maxH <= 1e-4) {
            return SurroundVolumeResult(
                success = false,
                phase = phase,
                truncatedSubPlaneVoxelCount = subPlaneNoiseCount,
                supportingPlane = alignedPlane,
                errorCode = SurroundVolumeErrorCode.NO_FOREGROUND_GEOMETRY,
                message = "未偵測到足夠的前景深度或輪廓點雲，請靠近並環繞拍攝。"
            )
        }

        val bounds = computeAdaptiveBounds(minU, maxU, minV, maxV, maxH)

        // 2. Prepare binary silhouettes per keyframe (mask or rasterized depth points)
        val silhouettes = prepareSilhouettes(keyframes, basis)
        if (silhouettes.isEmpty()) {
            return SurroundVolumeResult(
                success = false,
                phase = phase,
                truncatedSubPlaneVoxelCount = subPlaneNoiseCount,
                adaptiveBounds = bounds,
                supportingPlane = alignedPlane,
                errorCode = SurroundVolumeErrorCode.NO_FOREGROUND_GEOMETRY,
                message = "無有效視角遮罩，無法進行體素雕刻。"
            )
        }

        // 3. Space Carving over 48 x 48 x 48 grid
        val n = gridResolution
        val n2 = n * n
        val totalVoxels = n * n * n
        var grid = carveVoxels(silhouettes, basis, bounds, maxMissTolerance = 0)
        var occupied = keepLargestConnectedComponent(grid, n)
        if (occupied < MIN_OCCUPIED_VOXELS && silhouettes.size >= 5) {
            grid = carveVoxels(silhouettes, basis, bounds, maxMissTolerance = 1)
            occupied = keepLargestConnectedComponent(grid, n)
        }

        if (occupied < MIN_OCCUPIED_VOXELS) {
            return SurroundVolumeResult(
                success = false,
                phase = phase,
                occupiedVoxelCount = occupied,
                truncatedSubPlaneVoxelCount = subPlaneNoiseCount,
                adaptiveBounds = bounds,
                supportingPlane = alignedPlane,
                errorCode = SurroundVolumeErrorCode.DEGENERATE_VOXEL_VOLUME,
                message = "重建體素過少（$occupied 格），請確認目標位於中心且沒有被遮擋後補拍。"
            )
        }

        // 4. Seal small bottom gaps down to RANSAC plane (iy = 0) so bottom sits flush & closed
        for (ix in 0 until n) {
            for (iz in 0 until n) {
                var lowestIy = -1
                for (iy in 0 until n) {
                    if (grid[idx(ix, iy, iz, n, n2)]) {
                        lowestIy = iy
                        break
                    }
                }
                if (lowestIy in 1..4) {
                    for (iy in 0 until lowestIy) {
                        grid[idx(ix, iy, iz, n, n2)] = true
                    }
                }
            }
        }
        occupied = grid.count { it }

        // 5. Extract outward-CCW boundary mesh + Divergence Theorem volume + watertight check
        val meshStats = buildWatertightBoundaryMesh(grid, n, basis, bounds)
        val scale = if (scaleCalibrationFactor.isFinite() && scaleCalibrationFactor > 0.0) {
            scaleCalibrationFactor
        } else {
            1.0
        }
        val finalVolume = max(0.0, meshStats.volumeCubicMeters) * scale * scale * scale
        val finalArea = max(0.0, meshStats.surfaceAreaSqMeters) * scale * scale

        if (!finalVolume.isFinite() || finalVolume <= 1e-7 || !meshStats.isWatertight) {
            return SurroundVolumeResult(
                success = false,
                phase = phase,
                occupiedVoxelCount = occupied,
                triangleCount = meshStats.triangles.size,
                isWatertight = meshStats.isWatertight,
                truncatedSubPlaneVoxelCount = subPlaneNoiseCount,
                adaptiveBounds = bounds,
                supportingPlane = alignedPlane,
                errorCode = SurroundVolumeErrorCode.DEGENERATE_VOXEL_VOLUME,
                message = "3D 網格未完全封閉或體積異常，請補拍缺失角度後再試。"
            )
        }

        // Compute tight occupied bounds (L, W, H) and 8 world wireframe corners
        val tight = computeOccupiedTightBox(grid, n, basis, bounds)

        return SurroundVolumeResult(
            success = true,
            phase = phase,
            volumeCubicMeters = finalVolume,
            surfaceAreaSqMeters = finalArea,
            lengthMeters = tight.lenU * scale,
            widthMeters = tight.lenW * scale,
            heightMeters = tight.lenH * scale,
            occupiedVoxelCount = occupied,
            triangleCount = meshStats.triangles.size,
            isWatertight = true,
            truncatedSubPlaneVoxelCount = subPlaneNoiseCount,
            adaptiveBounds = bounds,
            supportingPlane = alignedPlane,
            wireframeCorners = tight.corners,
            triangles = meshStats.triangles,
            message = "已建立封閉 3D 網格（${occupied} 體素，${meshStats.triangles.size} 三角面）"
        )
    }

    private fun computeAdaptiveBounds(
        rawMinU: Double,
        rawMaxU: Double,
        rawMinV: Double,
        rawMaxV: Double,
        rawMaxH: Double
    ): AdaptiveVoxelBounds {
        val rawWidthU = (rawMaxU - rawMinU).coerceAtLeast(0.03)
        val rawDepthV = (rawMaxV - rawMinV).coerceAtLeast(0.03)
        val rawHeightH = rawMaxH.coerceAtLeast(0.03)

        val centerU = 0.5 * (rawMinU + rawMaxU)
        val centerV = 0.5 * (rawMinV + rawMaxV)

        val spanU = (rawWidthU * (1.0 + safetyMarginRatio)).coerceIn(MIN_SPAN_METERS, MAX_SPAN_METERS)
        val spanV = (rawDepthV * (1.0 + safetyMarginRatio)).coerceIn(MIN_SPAN_METERS, MAX_SPAN_METERS)
        val spanH = (rawHeightH * (1.0 + safetyMarginRatio)).coerceIn(MIN_SPAN_METERS, MAX_SPAN_METERS)

        return AdaptiveVoxelBounds(
            minU = centerU - 0.5 * spanU,
            maxU = centerU + 0.5 * spanU,
            minH = 0.0, // Flush to RANSAC supporting plane so sub-plane noise is never sculpted
            maxH = spanH,
            minV = centerV - 0.5 * spanV,
            maxV = centerV + 0.5 * spanV,
            rawWidthU = rawWidthU,
            rawDepthV = rawDepthV,
            rawHeightH = rawHeightH,
            safetyMarginRatio = safetyMarginRatio,
            gridResolution = gridResolution
        )
    }

    private class SilhouetteFrame(
        val keyframe: SurroundKeyframe,
        val foreground: BooleanArray
    )

    private fun prepareSilhouettes(
        keyframes: List<SurroundKeyframe>,
        basis: PlaneBasis3D
    ): List<SilhouetteFrame> {
        val out = mutableListOf<SilhouetteFrame>()
        val projXY = FloatArray(2)
        for (kf in keyframes) {
            if (kf.imageWidth <= 0 || kf.imageHeight <= 0 ||
                !ArMath.isMatrixValid(kf.viewMatrix) || !ArMath.isMatrixValid(kf.projectionMatrix)
            ) {
                continue
            }
            val total = kf.imageWidth * kf.imageHeight
            val fg = BooleanArray(total)
            var fgCount = 0

            val mask = kf.foregroundMask
            if (mask != null && mask.size >= total) {
                for (i in 0 until total) {
                    val v = mask[i]
                    if (v.isFinite() && v >= kf.maskThreshold) {
                        fg[i] = true
                        fgCount++
                    }
                }
            } else if (kf.depthPointsWorld.isNotEmpty()) {
                val radius = max(3, min(kf.imageWidth, kf.imageHeight) / 36)
                for (pt in kf.depthPointsWorld) {
                    if (!pt.x.isFinite() || !pt.y.isFinite() || !pt.z.isFinite()) continue
                    val (_, h, _) = basis.toLocal(pt)
                    if (h < -0.01) continue
                    if (ArMath.projectCoordsToScreen(
                            pt.x, pt.y, pt.z,
                            kf.viewMatrix, kf.projectionMatrix,
                            kf.imageWidth, kf.imageHeight,
                            projXY
                        )
                    ) {
                        val cx = projXY[0].toInt()
                        val cy = projXY[1].toInt()
                        if (cx !in 0 until kf.imageWidth || cy !in 0 until kf.imageHeight) continue
                        val x0 = max(0, cx - radius)
                        val x1 = min(kf.imageWidth - 1, cx + radius)
                        val y0 = max(0, cy - radius)
                        val y1 = min(kf.imageHeight - 1, cy + radius)
                        for (yy in y0..y1) {
                            val row = yy * kf.imageWidth
                            for (xx in x0..x1) {
                                val idx = row + xx
                                if (!fg[idx]) {
                                    fg[idx] = true
                                    fgCount++
                                }
                            }
                        }
                    }
                }
            }

            if (fgCount >= 4) {
                out.add(SilhouetteFrame(kf, fg))
            }
        }
        return out
    }

    private fun carveVoxels(
        silhouettes: List<SilhouetteFrame>,
        basis: PlaneBasis3D,
        bounds: AdaptiveVoxelBounds,
        maxMissTolerance: Int
    ): BooleanArray {
        val n = gridResolution
        val n2 = n * n
        val grid = BooleanArray(n * n * n)
        val projXY = FloatArray(2)
        val vu = bounds.voxelSizeU
        val vh = bounds.voxelSizeH
        val vv = bounds.voxelSizeV

        for (ix in 0 until n) {
            val u = bounds.minU + (ix + 0.5) * vu
            for (iy in 0 until n) {
                val h = bounds.minH + (iy + 0.5) * vh
                for (iz in 0 until n) {
                    val w = bounds.minV + (iz + 0.5) * vv
                    val worldPt = basis.toWorld(u, h, w)
                    var observedCount = 0
                    var missCount = 0
                    for (sil in silhouettes) {
                        val kf = sil.keyframe
                        if (ArMath.projectCoordsToScreen(
                                worldPt.x, worldPt.y, worldPt.z,
                                kf.viewMatrix, kf.projectionMatrix,
                                kf.imageWidth, kf.imageHeight,
                                projXY
                            )
                        ) {
                            val px = projXY[0].toInt()
                            val py = projXY[1].toInt()
                            if (px in 0 until kf.imageWidth && py in 0 until kf.imageHeight) {
                                observedCount++
                                if (!isForegroundNeighborhood(sil.foreground, kf.imageWidth, kf.imageHeight, px, py)) {
                                    missCount++
                                    if (missCount > maxMissTolerance) break
                                }
                            }
                        }
                    }
                    if (observedCount >= min(2, silhouettes.size) && missCount <= maxMissTolerance) {
                        grid[idx(ix, iy, iz, n, n2)] = true
                    }
                }
            }
        }
        return grid
    }

    private fun isForegroundNeighborhood(
        fg: BooleanArray,
        width: Int,
        height: Int,
        px: Int,
        py: Int
    ): Boolean {
        if (fg[py * width + px]) return true
        val x0 = max(0, px - 1)
        val x1 = min(width - 1, px + 1)
        val y0 = max(0, py - 1)
        val y1 = min(height - 1, py + 1)
        for (yy in y0..y1) {
            val row = yy * width
            for (xx in x0..x1) {
                if (fg[row + xx]) return true
            }
        }
        return false
    }

    private fun keepLargestConnectedComponent(grid: BooleanArray, n: Int): Int {
        val n2 = n * n
        val total = grid.size
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        var bestComponent = IntArray(0)
        var bestCount = 0

        for (start in 0 until total) {
            if (!grid[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            val comp = IntArray(total)
            var count = 0

            while (head < tail) {
                val cur = queue[head++]
                comp[count++] = cur
                val ix = cur / n2
                val rem = cur % n2
                val iy = rem / n
                val iz = rem % n

                if (ix > 0) {
                    val nb = cur - n2
                    if (grid[nb] && !visited[nb]) { visited[nb] = true; queue[tail++] = nb }
                }
                if (ix + 1 < n) {
                    val nb = cur + n2
                    if (grid[nb] && !visited[nb]) { visited[nb] = true; queue[tail++] = nb }
                }
                if (iy > 0) {
                    val nb = cur - n
                    if (grid[nb] && !visited[nb]) { visited[nb] = true; queue[tail++] = nb }
                }
                if (iy + 1 < n) {
                    val nb = cur + n
                    if (grid[nb] && !visited[nb]) { visited[nb] = true; queue[tail++] = nb }
                }
                if (iz > 0) {
                    val nb = cur - 1
                    if (grid[nb] && !visited[nb]) { visited[nb] = true; queue[tail++] = nb }
                }
                if (iz + 1 < n) {
                    val nb = cur + 1
                    if (grid[nb] && !visited[nb]) { visited[nb] = true; queue[tail++] = nb }
                }
            }

            if (count > bestCount) {
                bestCount = count
                bestComponent = comp.copyOf(count)
            }
        }

        grid.fill(false)
        for (i in bestComponent) {
            grid[i] = true
        }
        return bestCount
    }

    private data class BoundaryMeshStats(
        val triangles: List<MeshTriangle3D>,
        val volumeCubicMeters: Double,
        val surfaceAreaSqMeters: Double,
        val isWatertight: Boolean
    )

    private fun buildWatertightBoundaryMesh(
        grid: BooleanArray,
        n: Int,
        basis: PlaneBasis3D,
        bounds: AdaptiveVoxelBounds
    ): BoundaryMeshStats {
        val n2 = n * n
        val p1 = n + 1
        val p1Sq = p1 * p1
        val triangles = mutableListOf<MeshTriangle3D>()
        val edgeUseCount = HashMap<Long, Int>(4096)

        val worldCorners = arrayOfNulls<Point3D>(p1 * p1 * p1)
        fun vertexPoint(vx: Int, vy: Int, vz: Int): Point3D {
            val vIdx = vx * p1Sq + vy * p1 + vz
            val existing = worldCorners[vIdx]
            if (existing != null) return existing
            val created = basis.toWorld(
                bounds.minU + vx * bounds.voxelSizeU,
                bounds.minH + vy * bounds.voxelSizeH,
                bounds.minV + vz * bounds.voxelSizeV
            )
            worldCorners[vIdx] = created
            return created
        }

        fun vertexId(vx: Int, vy: Int, vz: Int): Long =
            (vx.toLong() * p1Sq + vy.toLong() * p1 + vz.toLong())

        fun recordEdge(a: Long, b: Long) {
            val lo = min(a, b)
            val hi = max(a, b)
            val key = (lo shl 24) or hi
            edgeUseCount[key] = (edgeUseCount[key] ?: 0) + 1
        }

        var signedVol6 = 0.0
        var totalArea = 0.0
        val ox = basis.origin.x
        val oy = basis.origin.y
        val oz = basis.origin.z

        fun emitTri(id0: Long, id1: Long, id2: Long, p0: Point3D, p1p: Point3D, p2: Point3D) {
            triangles.add(MeshTriangle3D(p0, p1p, p2))
            recordEdge(id0, id1)
            recordEdge(id1, id2)
            recordEdge(id2, id0)

            val ax = p0.x - ox; val ay = p0.y - oy; val az = p0.z - oz
            val bx = p1p.x - ox; val by = p1p.y - oy; val bz = p1p.z - oz
            val cx = p2.x - ox; val cy = p2.y - oy; val cz = p2.z - oz
            val crossX = by * cz - bz * cy
            val crossY = bz * cx - bx * cz
            val crossZ = bx * cy - by * cx
            signedVol6 += ax * crossX + ay * crossY + az * crossZ

            val ex1 = p1p.x - p0.x; val ey1 = p1p.y - p0.y; val ez1 = p1p.z - p0.z
            val ex2 = p2.x - p0.x; val ey2 = p2.y - p0.y; val ez2 = p2.z - p0.z
            val nx = ey1 * ez2 - ez1 * ey2
            val ny = ez1 * ex2 - ex1 * ez2
            val nz = ex1 * ey2 - ey1 * ex2
            totalArea += 0.5 * sqrt(nx * nx + ny * ny + nz * nz)
        }

        fun emitQuad(
            ax: Int, ay: Int, az: Int,
            bx: Int, by: Int, bz: Int,
            cx: Int, cy: Int, cz: Int,
            dx: Int, dy: Int, dz: Int
        ) {
            val id0 = vertexId(ax, ay, az)
            val id1 = vertexId(bx, by, bz)
            val id2 = vertexId(cx, cy, cz)
            val id3 = vertexId(dx, dy, dz)
            val p0 = vertexPoint(ax, ay, az)
            val p1p = vertexPoint(bx, by, bz)
            val p2 = vertexPoint(cx, cy, cz)
            val p3 = vertexPoint(dx, dy, dz)
            emitTri(id0, id1, id2, p0, p1p, p2)
            emitTri(id0, id2, id3, p0, p2, p3)
        }

        fun isOccupied(ix: Int, iy: Int, iz: Int): Boolean {
            if (ix !in 0 until n || iy !in 0 until n || iz !in 0 until n) return false
            return grid[idx(ix, iy, iz, n, n2)]
        }

        // Right-handed (U, N, W): every face emits CCW vertices when viewed from outside.
        for (ix in 0 until n) {
            for (iy in 0 until n) {
                for (iz in 0 until n) {
                    if (!grid[idx(ix, iy, iz, n, n2)]) continue

                    // -U face (normal -U = W x N)
                    if (!isOccupied(ix - 1, iy, iz)) {
                        emitQuad(
                            ix, iy, iz,
                            ix, iy, iz + 1,
                            ix, iy + 1, iz + 1,
                            ix, iy + 1, iz
                        )
                    }
                    // +U face (normal +U = N x W)
                    if (!isOccupied(ix + 1, iy, iz)) {
                        emitQuad(
                            ix + 1, iy, iz,
                            ix + 1, iy + 1, iz,
                            ix + 1, iy + 1, iz + 1,
                            ix + 1, iy, iz + 1
                        )
                    }
                    // -N face (bottom, normal -N = U x W)
                    if (!isOccupied(ix, iy - 1, iz)) {
                        emitQuad(
                            ix, iy, iz,
                            ix + 1, iy, iz,
                            ix + 1, iy, iz + 1,
                            ix, iy, iz + 1
                        )
                    }
                    // +N face (top, normal +N = W x U)
                    if (!isOccupied(ix, iy + 1, iz)) {
                        emitQuad(
                            ix, iy + 1, iz,
                            ix, iy + 1, iz + 1,
                            ix + 1, iy + 1, iz + 1,
                            ix + 1, iy + 1, iz
                        )
                    }
                    // -W face (normal -W = N x U)
                    if (!isOccupied(ix, iy, iz - 1)) {
                        emitQuad(
                            ix, iy, iz,
                            ix, iy + 1, iz,
                            ix + 1, iy + 1, iz,
                            ix + 1, iy, iz
                        )
                    }
                    // +W face (normal +W = U x N)
                    if (!isOccupied(ix, iy, iz + 1)) {
                        emitQuad(
                            ix, iy, iz + 1,
                            ix + 1, iy, iz + 1,
                            ix + 1, iy + 1, iz + 1,
                            ix, iy + 1, iz + 1
                        )
                    }
                }
            }
        }

        val watertight = triangles.isNotEmpty() &&
            edgeUseCount.values.all { it >= 2 && it % 2 == 0 }

        return BoundaryMeshStats(
            triangles = triangles,
            volumeCubicMeters = signedVol6 / 6.0,
            surfaceAreaSqMeters = totalArea,
            isWatertight = watertight
        )
    }

    private data class TightBoxResult(
        val lenU: Double,
        val lenW: Double,
        val lenH: Double,
        val corners: List<Point3D>
    )

    private fun computeOccupiedTightBox(
        grid: BooleanArray,
        n: Int,
        basis: PlaneBasis3D,
        bounds: AdaptiveVoxelBounds
    ): TightBoxResult {
        val n2 = n * n
        var minIx = n; var maxIx = -1
        var minIy = n; var maxIy = -1
        var minIz = n; var maxIz = -1
        for (ix in 0 until n) {
            for (iy in 0 until n) {
                for (iz in 0 until n) {
                    if (grid[idx(ix, iy, iz, n, n2)]) {
                        if (ix < minIx) minIx = ix
                        if (ix > maxIx) maxIx = ix
                        if (iy < minIy) minIy = iy
                        if (iy > maxIy) maxIy = iy
                        if (iz < minIz) minIz = iz
                        if (iz > maxIz) maxIz = iz
                    }
                }
            }
        }

        val u0 = bounds.minU + minIx * bounds.voxelSizeU
        val u1 = bounds.minU + (maxIx + 1) * bounds.voxelSizeU
        val h0 = bounds.minH + minIy * bounds.voxelSizeH
        val h1 = bounds.minH + (maxIy + 1) * bounds.voxelSizeH
        val w0 = bounds.minV + minIz * bounds.voxelSizeV
        val w1 = bounds.minV + (maxIz + 1) * bounds.voxelSizeV

        val corners = listOf(
            basis.toWorld(u0, h0, w0),
            basis.toWorld(u1, h0, w0),
            basis.toWorld(u1, h0, w1),
            basis.toWorld(u0, h0, w1),
            basis.toWorld(u0, h1, w0),
            basis.toWorld(u1, h1, w0),
            basis.toWorld(u1, h1, w1),
            basis.toWorld(u0, h1, w1)
        )
        return TightBoxResult(
            lenU = (u1 - u0).coerceAtLeast(0.0),
            lenW = (w1 - w0).coerceAtLeast(0.0),
            lenH = (h1 - h0).coerceAtLeast(0.0),
            corners = corners
        )
    }

    private fun idx(ix: Int, iy: Int, iz: Int, n: Int, n2: Int): Int = ix * n2 + iy * n + iz
}
