package com.example.logic.ar

import com.example.ui.viewmodel.Point3D

enum class SurroundVolumePhase {
    PHASE_1_VOXEL_CARVING,
    PHASE_2_DEPTH_FUSION_SURFACE_NETS
}

enum class SurroundVolumeErrorCode {
    ANCHOR_NOT_LOCKED,
    TRACKING_UNSTABLE,
    LOW_LIGHT_LOCK,
    EXCESSIVE_POSE_DRIFT,
    INSUFFICIENT_FRAMES,
    INSUFFICIENT_ANGULAR_SPAN,
    NO_FOREGROUND_GEOMETRY,
    DEGENERATE_VOXEL_VOLUME
}

data class SurroundKeyframe(
    val id: String,
    val cameraPosition: Point3D,
    val viewMatrix: FloatArray,
    val projectionMatrix: FloatArray,
    val imageWidth: Int,
    val imageHeight: Int,
    val foregroundMask: FloatArray? = null,
    val maskThreshold: Float = 0.5f,
    val depthPointsWorld: List<Point3D> = emptyList(),
    val lightIntensity: Float = 1.0f,
    val isTrackingNormal: Boolean = true,
    val anchorDriftMeters: Double = 0.0,
    val timestampMs: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SurroundKeyframe) return false
        return id == other.id && timestampMs == other.timestampMs
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + timestampMs.hashCode()
        return result
    }
}

data class AdaptiveVoxelBounds(
    val minU: Double,
    val maxU: Double,
    val minH: Double,
    val maxH: Double,
    val minV: Double,
    val maxV: Double,
    val rawWidthU: Double,
    val rawDepthV: Double,
    val rawHeightH: Double,
    val safetyMarginRatio: Double,
    val gridResolution: Int
) {
    val spanU: Double get() = maxU - minU
    val spanH: Double get() = maxH - minH
    val spanV: Double get() = maxV - minV
    val voxelSizeU: Double get() = spanU / gridResolution
    val voxelSizeH: Double get() = spanH / gridResolution
    val voxelSizeV: Double get() = spanV / gridResolution
    val singleVoxelVolume: Double get() = voxelSizeU * voxelSizeH * voxelSizeV
}

data class MeshTriangle3D(
    val v0: Point3D,
    val v1: Point3D,
    val v2: Point3D
)

data class SurroundCaptureStatus(
    val accepted: Boolean,
    val frameCount: Int,
    val coveredSectors: Set<Int>,
    val missingSectors: List<Int>,
    val angularSpanDeg: Double,
    val readyToReconstruct: Boolean,
    val errorCode: SurroundVolumeErrorCode? = null,
    val guidanceMessage: String
)

data class SurroundVolumeState(
    val centerAnchor: Point3D? = null,
    val supportingPlane: Plane3D? = null,
    val frameCount: Int = 0,
    val maxFrames: Int = 12,
    val coveredSectors: Set<Int> = emptySet(),
    val missingSectors: List<Int> = (0 until 8).toList(),
    val angularSpanDeg: Double = 0.0,
    val readyToReconstruct: Boolean = false,
    val isTrackingBlocked: Boolean = false,
    val blockingErrorCode: SurroundVolumeErrorCode? = null,
    val guidanceMessage: String = ""
)

data class SurroundVolumeResult(
    val success: Boolean,
    val phase: SurroundVolumePhase = SurroundVolumePhase.PHASE_1_VOXEL_CARVING,
    val volumeCubicMeters: Double = 0.0,
    val surfaceAreaSqMeters: Double = 0.0,
    val lengthMeters: Double = 0.0,
    val widthMeters: Double = 0.0,
    val heightMeters: Double = 0.0,
    val occupiedVoxelCount: Int = 0,
    val triangleCount: Int = 0,
    val isWatertight: Boolean = false,
    val truncatedSubPlaneVoxelCount: Int = 0,
    val adaptiveBounds: AdaptiveVoxelBounds? = null,
    val supportingPlane: Plane3D? = null,
    val wireframeCorners: List<Point3D> = emptyList(),
    val triangles: List<MeshTriangle3D> = emptyList(),
    val angularSpanDeg: Double = 0.0,
    val coveredSectors: Set<Int> = emptySet(),
    val missingSectors: List<Int> = emptyList(),
    val errorCode: SurroundVolumeErrorCode? = null,
    val message: String = ""
)

/**
 * Extension contract allowing Phase 1 (`48^3` adaptive space carving) and Phase 2
 * (cross-view depth map fusion + Surface Nets / Marching Cubes) to share one ViewModel API.
 */
interface SurroundVolumeReconstructor {
    val phase: SurroundVolumePhase

    fun reconstruct(
        centerAnchor: Point3D,
        supportingPlane: Plane3D,
        keyframes: List<SurroundKeyframe>,
        scaleCalibrationFactor: Double = 1.0
    ): SurroundVolumeResult
}
