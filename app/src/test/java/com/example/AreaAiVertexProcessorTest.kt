package com.example

import com.example.logic.ar.ArMath
import com.example.logic.ar.AreaAiVertexProcessor
import com.example.logic.ar.PixelPoint2D
import com.example.logic.ar.Plane3D
import com.example.ui.viewmodel.Point3D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class AreaAiVertexProcessorTest {

    @Test
    fun `mask contour extraction plus bounded Douglas-Peucker keeps 3 to 16 vertices`() {
        val width = 128
        val height = 128
        val mask = FloatArray(width * height) { 0f }

        // Draw primary filled circle of radius 34 centered at (64, 64)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val dx = x - 64
                val dy = y - 64
                if (dx * dx + dy * dy <= 34 * 34) {
                    mask[y * width + x] = 0.95f
                }
            }
        }
        // Inject tiny 2x2 outlier speck that must be ignored in favor of largest connected component
        mask[5 * width + 5] = 0.99f
        mask[5 * width + 6] = 0.99f
        mask[6 * width + 5] = 0.99f
        mask[6 * width + 6] = 0.99f

        val contour = AreaAiVertexProcessor.extractPrimaryContourFromMask(mask, width, height)
        assertTrue("Contour should be extracted with >= 20 pixels", contour.size >= 20)
        assertTrue("Should ignore tiny outlier island at (5,5)", contour.all { it.x >= 20f && it.y >= 20f })

        val simplified = AreaAiVertexProcessor.simplifyContourBounded(
            points = contour,
            canvasExtentPx = 128f,
            minVertices = 3,
            maxVertices = 16
        )
        assertTrue("Simplified vertices (${simplified.size}) must be within 3..16", simplified.size in 3..16)
        assertFalse(AreaAiVertexProcessor.hasSelfIntersection2D(simplified))
    }

    @Test
    fun `self-intersecting bowtie 2D polygon is repaired and unified to strict CCW`() {
        val bowtie = listOf(
            PixelPoint2D(10f, 10f),
            PixelPoint2D(110f, 110f),
            PixelPoint2D(110f, 10f),
            PixelPoint2D(10f, 110f)
        )
        assertTrue("Input bowtie must register self-intersection", AreaAiVertexProcessor.hasSelfIntersection2D(bowtie))

        val normalized = AreaAiVertexProcessor.normalizeSimpleCcwPolygon2D(bowtie)
        assertTrue(normalized.wasSelfIntersectionRepaired)
        assertFalse(
            "Normalized polygon must have zero self-intersections",
            AreaAiVertexProcessor.hasSelfIntersection2D(normalized.vertices)
        )
        assertTrue(
            "Normalized polygon must be strictly CCW (signedArea > 0)",
            normalized.signedAreaPx > 0.0
        )
        assertEquals(4, normalized.vertices.size)
        // Repaired 100x100 square should have area ~10000 px^2
        assertEquals(10_000.0, normalized.signedAreaPx, 1e-2)
    }

    @Test
    fun `clockwise 2D polygon is reversed to strict CCW`() {
        val cwSquare = listOf(
            PixelPoint2D(0f, 0f),
            PixelPoint2D(0f, 50f),
            PixelPoint2D(50f, 50f),
            PixelPoint2D(50f, 0f)
        )
        assertTrue(AreaAiVertexProcessor.signedArea2D(cwSquare) < 0.0)

        val normalized = AreaAiVertexProcessor.normalizeSimpleCcwPolygon2D(cwSquare)
        assertFalse(normalized.wasSelfIntersectionRepaired)
        assertTrue(normalized.signedAreaPx > 0.0)
        assertEquals(2500.0, normalized.signedAreaPx, 1e-3)
    }

    @Test
    fun `3D vertices with 3cm out-of-plane jitter project onto single Best-fit Plane within sub-millimeter residual`() {
        // True 2.0m x 1.5m rectangle on horizontal y = 0.40m plane, perturbed by ±3cm in Y
        val jitteredVertices = listOf(
            Point3D(0.0, 0.40 + 0.030, 0.0),
            Point3D(2.0, 0.40 - 0.028, 0.0),
            Point3D(2.0, 0.40 + 0.025, -1.5),
            Point3D(0.0, 0.40 - 0.027, -1.5)
        )

        val result = AreaAiVertexProcessor.projectPointsToCoplanarSimpleCcw3D(jitteredVertices)
        assertTrue(result.success)
        assertNotNull(result.fittedPlane)
        assertTrue(
            "Pre-projection deviation should detect ~3 cm jitter",
            result.preProjectionMaxDeviationMeters > 0.015
        )
        assertTrue(
            "Post-projection residual (${result.postProjectionMaxResidualMeters}) must be < 1 mm",
            result.postProjectionMaxResidualMeters < 1e-3
        )
        assertFalse(ArMath.isPolygonSelfIntersecting(result.points3D))

        // Area is computed strictly by ArMath.polygonArea
        val area = AreaAiVertexProcessor.computeAreaMetersSq(result.points3D)
        assertEquals(ArMath.polygonArea(result.points3D), area, 1e-12)
        // With symmetric jitter on a nearly horizontal best-fit plane, area remains ~3.0 m^2
        assertEquals(3.0, area, 0.05)
    }

    @Test
    fun `ARCore referencePlane aligns coplanar vertices and vertex edits recalculate exclusively via ArMath polygonArea`() {
        val arPlane = Plane3D(px = 0.0, py = -0.80, pz = -2.0, nx = 0.0, ny = 1.0, nz = 0.0)
        val noisyVertices = listOf(
            Point3D(0.0, -0.78, -2.0),
            Point3D(2.0, -0.82, -2.0),
            Point3D(2.0, -0.77, -3.5),
            Point3D(0.0, -0.83, -3.5)
        )

        val result = AreaAiVertexProcessor.projectPointsToCoplanarSimpleCcw3D(
            rawPoints3D = noisyVertices,
            referencePlane = arPlane
        )
        assertTrue(result.success)
        assertTrue(result.postProjectionMaxResidualMeters < 1e-9)
        // Every point must lie cleanly on y = -0.80
        for (p in result.points3D) {
            assertEquals(-0.80, p.y, 1e-9)
        }

        val scale = 1.10
        val initialArea = AreaAiVertexProcessor.computeAreaMetersSq(result.points3D, scale)
        assertEquals(3.0 * scale * scale, initialArea, 1e-9)

        // Simulate user dragging vertex index 1 (+0.5m along +X) -> becomes trapezoid of top 2.0, bottom 2.5, height 1.5 => 3.375 m^2
        val targetDragIdx = result.points3D.indexOfFirst { abs(it.x - 2.0) < 1e-3 && abs(it.z - (-2.0)) < 1e-3 }
        assertTrue(targetDragIdx >= 0)
        val edited = AreaAiVertexProcessor.adjustVertex(
            points3D = result.points3D,
            index = targetDragIdx,
            newPosition = Point3D(2.5, -0.72, -2.0), // off-plane drag input clamped onto arPlane
            fittedPlane = result.fittedPlane
        )
        assertEquals(-0.80, edited[targetDragIdx].y, 1e-9)

        val updatedArea = AreaAiVertexProcessor.computeAreaMetersSq(edited, scale)
        assertEquals(ArMath.polygonArea(edited) * scale * scale, updatedArea, 1e-12)
        assertEquals(3.375 * scale * scale, updatedArea, 1e-9)
    }

    @Test
    fun `end to end rectangular mask pipeline produces 4 coplanar vertices and deterministic area`() {
        val width = 100
        val height = 100
        val mask = FloatArray(width * height) { 0f }
        // 40x30 foreground rectangle from (20,25) to (59,54)
        for (y in 25..54) {
            for (x in 20..59) {
                mask[y * width + x] = 1.0f
            }
        }

        // Map pixel (x, y) to 2.0m x 1.5m world rectangle on y = 0.0 with deterministic ±1.5cm noise
        val res = AreaAiVertexProcessor.processMaskToCoplanarVertices(
            mask = mask,
            width = width,
            height = height,
            referencePlane = Plane3D(0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        ) { px ->
            val worldX = (px.x - 20f) / 39f * 2.0
            val worldZ = -(px.y - 25f) / 29f * 1.5
            val noiseY = 0.015 * sin(px.x * 2.0 * PI / 23.0) * cos(px.y * 2.0 * PI / 19.0)
            Point3D(worldX, noiseY, worldZ)
        }

        assertTrue(res.success)
        assertTrue(res.points3D.size in 4..8)
        assertTrue(res.postProjectionMaxResidualMeters < 1e-9)
        assertFalse(ArMath.isPolygonSelfIntersecting(res.points3D))

        val area = AreaAiVertexProcessor.computeAreaMetersSq(res.points3D)
        assertEquals(ArMath.polygonArea(res.points3D), area, 1e-12)
        assertEquals(3.0, area, 0.08)
    }
}
