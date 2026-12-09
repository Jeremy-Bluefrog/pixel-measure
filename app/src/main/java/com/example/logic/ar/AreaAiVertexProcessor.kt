package com.example.logic.ar

import com.example.ui.viewmodel.Point3D
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class PixelPoint2D(
    val x: Float,
    val y: Float
)

data class Plane3D(
    val px: Double,
    val py: Double,
    val pz: Double,
    val nx: Double,
    val ny: Double,
    val nz: Double
) {
    fun signedDistance(p: Point3D): Double =
        (p.x - px) * nx + (p.y - py) * ny + (p.z - pz) * nz

    fun projectPoint(p: Point3D): Point3D {
        val d = signedDistance(p)
        return p.copy(
            x = p.x - d * nx,
            y = p.y - d * ny,
            z = p.z - d * nz
        )
    }
}

data class NormalizedContour2D(
    val vertices: List<PixelPoint2D>,
    val wasSelfIntersectionRepaired: Boolean,
    val signedAreaPx: Double
)

data class AreaAiVertexResult(
    val success: Boolean,
    val points3D: List<Point3D>,
    val normalized2DVertices: List<PixelPoint2D>,
    val fittedPlane: Plane3D?,
    val wasSelfIntersectionRepaired: Boolean,
    val preProjectionMaxDeviationMeters: Double,
    val postProjectionMaxResidualMeters: Double,
    val warningMessage: String? = null
)

/**
 * Geometric pre-processor for AI-assisted area vertex creation.
 *
 * Strict invariant: AI ONLY proposes a segmentation mask or 2D boundary points.
 * This processor simplifies, repairs self-intersections, unifies CCW winding, and projects
 * vertices onto a single 3D best-fit / ARCore plane. Area itself is NEVER computed by AI and
 * always routes deterministically through [ArMath.polygonArea].
 */
object AreaAiVertexProcessor {

    const val DEFAULT_MIN_VERTICES = 3
    const val DEFAULT_MAX_VERTICES = 16
    private const val COS_25_DEG = 0.906307787

    /**
     * Full pipeline: 2D segmentation probability mask -> primary component boundary ->
     * Douglas-Peucker simplification (`3..16` vertices) -> self-intersection repair + CCW ->
     * 3D ray/depth projection -> single Best-fit / ARCore plane orthogonal projection.
     */
    fun processMaskToCoplanarVertices(
        mask: FloatArray,
        width: Int,
        height: Int,
        maskThreshold: Float = 0.5f,
        minVertices: Int = DEFAULT_MIN_VERTICES,
        maxVertices: Int = DEFAULT_MAX_VERTICES,
        referencePlane: Plane3D? = null,
        projectTo3D: (PixelPoint2D) -> Point3D?
    ): AreaAiVertexResult {
        val rawBoundary = extractPrimaryContourFromMask(
            mask = mask,
            width = width,
            height = height,
            threshold = maskThreshold
        )
        if (rawBoundary.size < 3) {
            return AreaAiVertexResult(
                success = false,
                points3D = emptyList(),
                normalized2DVertices = emptyList(),
                fittedPlane = null,
                wasSelfIntersectionRepaired = false,
                preProjectionMaxDeviationMeters = 0.0,
                postProjectionMaxResidualMeters = 0.0,
                warningMessage = "AI 遮罩有效前景不足，無法建立多邊形頂點，請改用手動打點。"
            )
        }
        return process2DContourToCoplanarVertices(
            rawContour2D = rawBoundary,
            canvasExtentPx = max(width, height).toFloat(),
            minVertices = minVertices,
            maxVertices = maxVertices,
            referencePlane = referencePlane,
            projectTo3D = projectTo3D
        )
    }

    /**
     * Pipeline starting from an arbitrary 2D contour or AI-proposed vertex list.
     */
    fun process2DContourToCoplanarVertices(
        rawContour2D: List<PixelPoint2D>,
        canvasExtentPx: Float = 640f,
        minVertices: Int = DEFAULT_MIN_VERTICES,
        maxVertices: Int = DEFAULT_MAX_VERTICES,
        referencePlane: Plane3D? = null,
        projectTo3D: (PixelPoint2D) -> Point3D?
    ): AreaAiVertexResult {
        val simplified = simplifyContourBounded(
            points = rawContour2D,
            canvasExtentPx = canvasExtentPx,
            minVertices = minVertices,
            maxVertices = maxVertices
        )
        if (simplified.size < 3) {
            return AreaAiVertexResult(
                success = false,
                points3D = emptyList(),
                normalized2DVertices = emptyList(),
                fittedPlane = null,
                wasSelfIntersectionRepaired = false,
                preProjectionMaxDeviationMeters = 0.0,
                postProjectionMaxResidualMeters = 0.0,
                warningMessage = "簡化後頂點數不足 3 個，無法形成有效面積區域。"
            )
        }

        val normalized2D = normalizeSimpleCcwPolygon2D(simplified)
        if (normalized2D.vertices.size < 3 || abs(normalized2D.signedAreaPx) < 1e-4) {
            return AreaAiVertexResult(
                success = false,
                points3D = emptyList(),
                normalized2DVertices = normalized2D.vertices,
                fittedPlane = null,
                wasSelfIntersectionRepaired = normalized2D.wasSelfIntersectionRepaired,
                preProjectionMaxDeviationMeters = 0.0,
                postProjectionMaxResidualMeters = 0.0,
                warningMessage = "輪廓退化為共線段，無法建立有效面積頂點。"
            )
        }

        val projectedPairs = normalized2D.vertices.mapNotNull { px ->
            val p3d = projectTo3D(px)
            if (p3d != null && p3d.x.isFinite() && p3d.y.isFinite() && p3d.z.isFinite()) {
                px to p3d
            } else {
                null
            }
        }
        if (projectedPairs.size < 3) {
            return AreaAiVertexResult(
                success = false,
                points3D = emptyList(),
                normalized2DVertices = normalized2D.vertices,
                fittedPlane = null,
                wasSelfIntersectionRepaired = normalized2D.wasSelfIntersectionRepaired,
                preProjectionMaxDeviationMeters = 0.0,
                postProjectionMaxResidualMeters = 0.0,
                warningMessage = "3D 空間投射有效點少於 3 個，請對準平面後重試。"
            )
        }

        val valid2D = projectedPairs.map { it.first }
        val raw3D = projectedPairs.map { it.second }
        val coplanarResult = projectPointsToCoplanarSimpleCcw3D(
            rawPoints3D = raw3D,
            referencePlane = referencePlane
        )
        return coplanarResult.copy(
            normalized2DVertices = valid2D,
            wasSelfIntersectionRepaired = normalized2D.wasSelfIntersectionRepaired || coplanarResult.wasSelfIntersectionRepaired
        )
    }

    /**
     * Fits a single Best-fit Plane (or snaps to [referencePlane] within 25°), projects all 3D
     * vertices orthogonally onto that plane, and ensures zero self-intersection + strict CCW
     * ordering in the plane's `(u, v)` basis.
     */
    fun projectPointsToCoplanarSimpleCcw3D(
        rawPoints3D: List<Point3D>,
        referencePlane: Plane3D? = null
    ): AreaAiVertexResult {
        val finitePoints = rawPoints3D.filter {
            it.x.isFinite() && it.y.isFinite() && it.z.isFinite()
        }
        if (finitePoints.size < 3) {
            return AreaAiVertexResult(
                success = false,
                points3D = emptyList(),
                normalized2DVertices = emptyList(),
                fittedPlane = null,
                wasSelfIntersectionRepaired = false,
                preProjectionMaxDeviationMeters = 0.0,
                postProjectionMaxResidualMeters = 0.0,
                warningMessage = "有效 3D 頂點少於 3 個，無法進行共面投影。"
            )
        }

        val plane = fitBestFitPlane3D(finitePoints, referencePlane)
            ?: return AreaAiVertexResult(
                success = false,
                points3D = emptyList(),
                normalized2DVertices = emptyList(),
                fittedPlane = null,
                wasSelfIntersectionRepaired = false,
                preProjectionMaxDeviationMeters = 0.0,
                postProjectionMaxResidualMeters = 0.0,
                warningMessage = "頂點共線或重疊，無法擬合支撐平面。"
            )

        var preMaxDev = 0.0
        val projected = finitePoints.map { p ->
            val dev = abs(plane.signedDistance(p))
            if (dev > preMaxDev) preMaxDev = dev
            plane.projectPoint(p)
        }

        // Build right-handed orthonormal (u, v) basis on `plane` so (u x v) == plane.normal
        val (uVec, vVec) = buildPlaneBasis(plane)
        val uvPoints = projected.map { p ->
            val dx = p.x - plane.px
            val dy = p.y - plane.py
            val dz = p.z - plane.pz
            PixelPoint2D(
                x = (dx * uVec[0] + dy * uVec[1] + dz * uVec[2]).toFloat(),
                y = (dx * vVec[0] + dy * vVec[1] + dz * vVec[2]).toFloat()
            )
        }

        // Verify simple + CCW in 3D plane space using exact Double precision (u, v)
        val uvDouble = projected.map { p ->
            val dx = p.x - plane.px
            val dy = p.y - plane.py
            val dz = p.z - plane.pz
            Pair(
                dx * uVec[0] + dy * uVec[1] + dz * uVec[2],
                dx * vVec[0] + dy * vVec[1] + dz * vVec[2]
            )
        }

        val (final3D, repairedIn3D) = enforceSimpleCcwInPlane3D(
            projectedPoints = projected,
            uvPoints = uvDouble,
            plane = plane,
            uVec = uVec,
            vVec = vVec
        )

        val finalUvPoints = final3D.map { p ->
            val dx = p.x - plane.px
            val dy = p.y - plane.py
            val dz = p.z - plane.pz
            PixelPoint2D(
                x = (dx * uVec[0] + dy * uVec[1] + dz * uVec[2]).toFloat(),
                y = (dx * vVec[0] + dy * vVec[1] + dz * vVec[2]).toFloat()
            )
        }

        var postMaxResidual = 0.0
        for (p in final3D) {
            val res = abs(plane.signedDistance(p))
            if (res > postMaxResidual) postMaxResidual = res
        }

        if (final3D.size < 3 || ArMath.polygonArea(final3D) < 1e-7) {
            return AreaAiVertexResult(
                success = false,
                points3D = emptyList(),
                normalized2DVertices = finalUvPoints,
                fittedPlane = plane,
                wasSelfIntersectionRepaired = repairedIn3D,
                preProjectionMaxDeviationMeters = preMaxDev,
                postProjectionMaxResidualMeters = postMaxResidual,
                warningMessage = "共面投影後面積過小或退化，請重新選取較大區域。"
            )
        }

        return AreaAiVertexResult(
            success = true,
            points3D = final3D,
            normalized2DVertices = finalUvPoints,
            fittedPlane = plane,
            wasSelfIntersectionRepaired = repairedIn3D,
            preProjectionMaxDeviationMeters = preMaxDev,
            postProjectionMaxResidualMeters = postMaxResidual
        )
    }

    /**
     * Deterministic area calculation — strictly delegates to [ArMath.polygonArea] and applies
     * [scaleCalibrationFactor]^2. AI is NEVER permitted to compute or override area.
     */
    fun computeAreaMetersSq(
        points3D: List<Point3D>,
        scaleCalibrationFactor: Double = 1.0
    ): Double {
        if (points3D.size < 3) return 0.0
        val scale = if (scaleCalibrationFactor.isFinite() && scaleCalibrationFactor > 0.0) {
            scaleCalibrationFactor
        } else {
            1.0
        }
        return ArMath.polygonArea(points3D) * scale * scale
    }

    /**
     * Allows manual user dragging/refinement of an AI-created vertex (optionally clamped onto
     * [fittedPlane]) while preserving deterministic [ArMath.polygonArea] recalculation.
     */
    fun adjustVertex(
        points3D: List<Point3D>,
        index: Int,
        newPosition: Point3D,
        fittedPlane: Plane3D? = null
    ): List<Point3D> {
        if (index !in points3D.indices) return points3D
        val snapped = fittedPlane?.projectPoint(newPosition) ?: newPosition
        val mutable = points3D.toMutableList()
        mutable[index] = snapped
        return mutable
    }

    /**
     * Extracts outer boundary pixels of the largest 4-connected foreground component using
     * Moore-Neighbor contour tracing.
     */
    fun extractPrimaryContourFromMask(
        mask: FloatArray,
        width: Int,
        height: Int,
        threshold: Float = 0.5f
    ): List<PixelPoint2D> {
        if (width < 3 || height < 3 || mask.size < width * height) return emptyList()

        val total = width * height
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        var bestPixels = IntArray(0)
        var bestCount = 0

        for (i in 0 until total) {
            if (visited[i] || !mask[i].isFinite() || mask[i] < threshold) continue
            var head = 0
            var tail = 0
            queue[tail++] = i
            visited[i] = true
            val component = IntArray(total)
            var compCount = 0

            while (head < tail) {
                val curr = queue[head++]
                component[compCount++] = curr
                val x = curr % width
                val y = curr / width

                if (x > 0) {
                    val n = curr - 1
                    if (!visited[n] && mask[n].isFinite() && mask[n] >= threshold) {
                        visited[n] = true; queue[tail++] = n
                    }
                }
                if (x + 1 < width) {
                    val n = curr + 1
                    if (!visited[n] && mask[n].isFinite() && mask[n] >= threshold) {
                        visited[n] = true; queue[tail++] = n
                    }
                }
                if (y > 0) {
                    val n = curr - width
                    if (!visited[n] && mask[n].isFinite() && mask[n] >= threshold) {
                        visited[n] = true; queue[tail++] = n
                    }
                }
                if (y + 1 < height) {
                    val n = curr + width
                    if (!visited[n] && mask[n].isFinite() && mask[n] >= threshold) {
                        visited[n] = true; queue[tail++] = n
                    }
                }
            }

            if (compCount > bestCount) {
                bestCount = compCount
                bestPixels = component.copyOf(compCount)
            }
        }

        if (bestCount < 4) return emptyList()

        val fg = BooleanArray(total)
        var startIdx = Int.MAX_VALUE
        for (idx in bestPixels) {
            fg[idx] = true
            if (idx < startIdx) startIdx = idx
        }

        val startX = startIdx % width
        val startY = startIdx / width

        // Clockwise Moore 8-neighborhood offsets starting from West (index 0)
        val dx = intArrayOf(-1, -1, 0, 1, 1, 1, 0, -1)
        val dy = intArrayOf(0, -1, -1, -1, 0, 1, 1, 1)

        fun isFg(x: Int, y: Int): Boolean =
            x in 0 until width && y in 0 until height && fg[y * width + x]

        val contour = mutableListOf<PixelPoint2D>()
        var cx = startX
        var cy = startY
        var enterDir = 0 // Backtrack pixel (startX - 1, startY) is at offset index 0
        var firstNextX = -1
        var firstNextY = -1
        val maxSteps = (bestCount * 8).coerceAtLeast(64)

        for (step in 0 until maxSteps) {
            if (contour.isEmpty() || contour.last().x != cx.toFloat() || contour.last().y != cy.toFloat()) {
                contour.add(PixelPoint2D(cx.toFloat(), cy.toFloat()))
            }

            var foundNext = false
            var nextX = cx
            var nextY = cy
            var nextEnterDir = enterDir
            var lastBgOffset = enterDir

            for (k in 0 until 8) {
                val dir = (enterDir + k) and 7
                val nx = cx + dx[dir]
                val ny = cy + dy[dir]
                if (isFg(nx, ny)) {
                    nextX = nx
                    nextY = ny
                    // Backtrack neighbor from the new pixel points back toward the last background pixel
                    val backX = cx + dx[lastBgOffset]
                    val backY = cy + dy[lastBgOffset]
                    nextEnterDir = offsetIndex(backX - nextX, backY - nextY)
                    foundNext = true
                    break
                } else {
                    lastBgOffset = dir
                }
            }

            if (!foundNext) break

            if (step == 0) {
                firstNextX = nextX
                firstNextY = nextY
            } else if (cx == startX && cy == startY && nextX == firstNextX && nextY == firstNextY) {
                break
            }

            cx = nextX
            cy = nextY
            enterDir = nextEnterDir
        }

        return dedupeConsecutive2D(contour, minDistancePx = 0.5f)
    }

    private fun offsetIndex(ox: Int, oy: Int): Int {
        return when {
            ox == -1 && oy == 0 -> 0
            ox == -1 && oy == -1 -> 1
            ox == 0 && oy == -1 -> 2
            ox == 1 && oy == -1 -> 3
            ox == 1 && oy == 0 -> 4
            ox == 1 && oy == 1 -> 5
            ox == 0 && oy == 1 -> 6
            ox == -1 && oy == 1 -> 7
            else -> 0
        }
    }

    /**
     * Simplifies a closed 2D polygon using diameter-split Ramer-Douglas-Peucker with adaptive
     * epsilon tuning so the output vertex count stays bounded within `[minVertices, maxVertices]`.
     */
    fun simplifyContourBounded(
        points: List<PixelPoint2D>,
        canvasExtentPx: Float = 640f,
        minVertices: Int = DEFAULT_MIN_VERTICES,
        maxVertices: Int = DEFAULT_MAX_VERTICES
    ): List<PixelPoint2D> {
        val cleaned = dedupeConsecutive2D(points, minDistancePx = 0.5f)
        if (cleaned.size < minVertices) return emptyList()
        if (cleaned.size <= maxVertices) {
            return simplifyClosedPolygonDp(cleaned, epsilon = 0.75)
                .let { if (it.size >= minVertices) it else cleaned }
        }

        // Compute bounding diagonal for scale-aware initial epsilon
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in cleaned) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        val diag = hypot((maxX - minX).toDouble(), (maxY - minY).toDouble())
            .coerceAtLeast(canvasExtentPx.toDouble() * 0.05)

        var epsilon = (diag * 0.012).coerceAtLeast(0.75)
        var candidate = simplifyClosedPolygonDp(cleaned, epsilon)

        var iter = 0
        while (candidate.size > maxVertices && iter < 24) {
            epsilon *= 1.35
            candidate = simplifyClosedPolygonDp(cleaned, epsilon)
            iter++
        }

        iter = 0
        while (candidate.size < minVertices && iter < 16 && epsilon > 0.1) {
            epsilon *= 0.5
            candidate = simplifyClosedPolygonDp(cleaned, epsilon)
            iter++
        }

        if (candidate.size < minVertices) {
            val hull = convexHull2D(cleaned)
            return if (hull.size >= minVertices) {
                if (hull.size > maxVertices) simplifyClosedPolygonDp(hull, epsilon) else hull
            } else {
                emptyList()
            }
        }
        return candidate
    }

    private fun simplifyClosedPolygonDp(
        ring: List<PixelPoint2D>,
        epsilon: Double
    ): List<PixelPoint2D> {
        val n = ring.size
        if (n <= 3) return ring

        var cx = 0.0
        var cy = 0.0
        for (p in ring) {
            cx += p.x
            cy += p.y
        }
        cx /= n
        cy /= n

        var idxA = 0
        var maxDistA = -1.0
        for (i in 0 until n) {
            val d = hypot((ring[i].x - cx), (ring[i].y - cy))
            if (d > maxDistA) {
                maxDistA = d
                idxA = i
            }
        }

        var idxB = (idxA + n / 2) % n
        var maxDistB = -1.0
        for (i in 0 until n) {
            if (i == idxA) continue
            val d = hypot((ring[i].x - ring[idxA].x).toDouble(), (ring[i].y - ring[idxA].y).toDouble())
            if (d > maxDistB) {
                maxDistB = d
                idxB = i
            }
        }

        val chain1 = mutableListOf<PixelPoint2D>()
        var cur = idxA
        while (true) {
            chain1.add(ring[cur])
            if (cur == idxB) break
            cur = (cur + 1) % n
        }

        val chain2 = mutableListOf<PixelPoint2D>()
        cur = idxB
        while (true) {
            chain2.add(ring[cur])
            if (cur == idxA) break
            cur = (cur + 1) % n
        }

        val simp1 = douglasPeuckerOpen(chain1, epsilon)
        val simp2 = douglasPeuckerOpen(chain2, epsilon)

        val merged = mutableListOf<PixelPoint2D>()
        if (simp1.size > 1) merged.addAll(simp1.dropLast(1)) else merged.addAll(simp1)
        if (simp2.size > 1) merged.addAll(simp2.dropLast(1)) else merged.addAll(simp2)
        return dedupeConsecutive2D(merged, minDistancePx = 0.5f)
    }

    private fun douglasPeuckerOpen(
        points: List<PixelPoint2D>,
        epsilon: Double
    ): List<PixelPoint2D> {
        if (points.size <= 2) return points
        val start = points.first()
        val end = points.last()

        var maxDist = -1.0
        var maxIdx = 0
        for (i in 1 until points.lastIndex) {
            val d = perpendicularDistance2D(points[i], start, end)
            if (d > maxDist) {
                maxDist = d
                maxIdx = i
            }
        }

        return if (maxDist > epsilon) {
            val left = douglasPeuckerOpen(points.subList(0, maxIdx + 1), epsilon)
            val right = douglasPeuckerOpen(points.subList(maxIdx, points.size), epsilon)
            left.dropLast(1) + right
        } else {
            listOf(start, end)
        }
    }

    /**
     * Checks whether a 2D polygon has any intersecting non-adjacent edges, repairs crossings via
     * 2-opt uncrossing (or convex hull fallback), and enforces strict CCW winding (`signedArea > 0`).
     */
    fun normalizeSimpleCcwPolygon2D(points: List<PixelPoint2D>): NormalizedContour2D {
        val pts = dedupeConsecutive2D(points, minDistancePx = 0.5f).toMutableList()
        if (pts.size < 3) {
            return NormalizedContour2D(pts, wasSelfIntersectionRepaired = false, signedAreaPx = 0.0)
        }

        val coords = pts.map { it.x.toDouble() to it.y.toDouble() }.toMutableList()
        var repaired = false
        if (hasSelfIntersection2DDouble(coords)) {
            repaired = true
            val uncrossed = untangleTwoOpt(coords)
            coords.clear()
            coords.addAll(uncrossed)
            if (hasSelfIntersection2DDouble(coords) || abs(signedArea2DDouble(coords)) < 1e-4) {
                val hull = convexHullDouble(coords)
                coords.clear()
                coords.addAll(hull)
            }
        }

        var area = signedArea2DDouble(coords)
        if (area < 0.0) {
            coords.reverse()
            area = signedArea2DDouble(coords)
        }

        val outPts = coords.map { PixelPoint2D(it.first.toFloat(), it.second.toFloat()) }
        return NormalizedContour2D(
            vertices = outPts,
            wasSelfIntersectionRepaired = repaired,
            signedAreaPx = area
        )
    }

    fun hasSelfIntersection2D(points: List<PixelPoint2D>): Boolean {
        return hasSelfIntersection2DDouble(points.map { it.x.toDouble() to it.y.toDouble() })
    }

    fun signedArea2D(points: List<PixelPoint2D>): Double {
        return signedArea2DDouble(points.map { it.x.toDouble() to it.y.toDouble() })
    }

    private fun enforceSimpleCcwInPlane3D(
        projectedPoints: List<Point3D>,
        uvPoints: List<Pair<Double, Double>>,
        plane: Plane3D,
        uVec: DoubleArray,
        vVec: DoubleArray
    ): Pair<List<Point3D>, Boolean> {
        val workUv = uvPoints.toMutableList()
        val workPts = projectedPoints.toMutableList()
        var repaired = false

        if (hasSelfIntersection2DDouble(workUv)) {
            repaired = true
            val untangled = untangleTwoOptWithPayload(workUv, workPts)
            if (hasSelfIntersection2DDouble(untangled.first) || abs(signedArea2DDouble(untangled.first)) < 1e-7) {
                val hullUv = convexHullDouble(workUv)
                val reconstructed = hullUv.map { (u, v) ->
                    Point3D(
                        x = plane.px + u * uVec[0] + v * vVec[0],
                        y = plane.py + u * uVec[1] + v * vVec[1],
                        z = plane.pz + u * uVec[2] + v * vVec[2],
                        isArPrecision = workPts.all { it.isArPrecision }
                    )
                }
                return Pair(reconstructed, true)
            } else {
                workUv.clear(); workUv.addAll(untangled.first)
                workPts.clear(); workPts.addAll(untangled.second)
            }
        }

        if (signedArea2DDouble(workUv) < 0.0) {
            workPts.reverse()
        }
        return Pair(workPts, repaired)
    }

    private fun untangleTwoOpt(coords: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
        return untangleTwoOptWithPayload(coords, coords).first
    }

    private fun <T> untangleTwoOptWithPayload(
        coords: List<Pair<Double, Double>>,
        payload: List<T>
    ): Pair<List<Pair<Double, Double>>, List<T>> {
        val n = coords.size
        if (n < 4) return Pair(coords, payload)
        val c = coords.toMutableList()
        val p = payload.toMutableList()
        val maxIterations = n * n * 2

        for (iter in 0 until maxIterations) {
            var swapped = false
            outer@ for (i in 0 until n) {
                val iNext = (i + 1) % n
                for (j in i + 2 until n) {
                    val jNext = (j + 1) % n
                    if (i == 0 && jNext == 0) continue
                    if (segmentsIntersectDouble(
                            c[i].first, c[i].second, c[iNext].first, c[iNext].second,
                            c[j].first, c[j].second, c[jNext].first, c[jNext].second
                        )
                    ) {
                        // Reverse sub-range (i + 1 .. j) to eliminate crossing
                        var left = i + 1
                        var right = j
                        while (left < right) {
                            val tmpC = c[left]; c[left] = c[right]; c[right] = tmpC
                            val tmpP = p[left]; p[left] = p[right]; p[right] = tmpP
                            left++
                            right--
                        }
                        swapped = true
                        break@outer
                    }
                }
            }
            if (!swapped) break
        }
        return Pair(c, p)
    }

    private fun hasSelfIntersection2DDouble(coords: List<Pair<Double, Double>>): Boolean {
        val n = coords.size
        if (n < 4) return false
        for (i in 0 until n) {
            val iNext = (i + 1) % n
            for (j in i + 2 until n) {
                val jNext = (j + 1) % n
                if (i == 0 && jNext == 0) continue
                if (segmentsIntersectDouble(
                        coords[i].first, coords[i].second, coords[iNext].first, coords[iNext].second,
                        coords[j].first, coords[j].second, coords[jNext].first, coords[jNext].second
                    )
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun segmentsIntersectDouble(
        ax: Double, ay: Double, bx: Double, by: Double,
        cx: Double, cy: Double, dx: Double, dy: Double
    ): Boolean {
        val eps = 1e-9
        if (max(ax, bx) + eps < min(cx, dx) || max(cx, dx) + eps < min(ax, bx) ||
            max(ay, by) + eps < min(cy, dy) || max(cy, dy) + eps < min(ay, by)
        ) {
            return false
        }

        fun orient(px: Double, py: Double, qx: Double, qy: Double, rx: Double, ry: Double): Double =
            (qx - px) * (ry - py) - (qy - py) * (rx - px)

        fun onSeg(px: Double, py: Double, qx: Double, qy: Double, rx: Double, ry: Double): Boolean =
            rx >= min(px, qx) - eps && rx <= max(px, qx) + eps &&
                ry >= min(py, qy) - eps && ry <= max(py, qy) + eps

        val o1 = orient(ax, ay, bx, by, cx, cy)
        val o2 = orient(ax, ay, bx, by, dx, dy)
        val o3 = orient(cx, cy, dx, dy, ax, ay)
        val o4 = orient(cx, cy, dx, dy, bx, by)

        if (((o1 > eps && o2 < -eps) || (o1 < -eps && o2 > eps)) &&
            ((o3 > eps && o4 < -eps) || (o3 < -eps && o4 > eps))
        ) {
            return true
        }
        if (abs(o1) <= eps && onSeg(ax, ay, bx, by, cx, cy)) return true
        if (abs(o2) <= eps && onSeg(ax, ay, bx, by, dx, dy)) return true
        if (abs(o3) <= eps && onSeg(cx, cy, dx, dy, ax, ay)) return true
        if (abs(o4) <= eps && onSeg(cx, cy, dx, dy, bx, by)) return true
        return false
    }

    private fun signedArea2DDouble(coords: List<Pair<Double, Double>>): Double {
        if (coords.size < 3) return 0.0
        var sum = 0.0
        val n = coords.size
        for (i in 0 until n) {
            val j = (i + 1) % n
            sum += coords[i].first * coords[j].second - coords[j].first * coords[i].second
        }
        return 0.5 * sum
    }

    private fun convexHull2D(points: List<PixelPoint2D>): List<PixelPoint2D> {
        val hull = convexHullDouble(points.map { it.x.toDouble() to it.y.toDouble() })
        return hull.map { PixelPoint2D(it.first.toFloat(), it.second.toFloat()) }
    }

    /**
     * Andrew's monotone chain 2D convex hull returning vertices in strict CCW order.
     */
    private fun convexHullDouble(points: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
        val sorted = points.distinct().sortedWith(compareBy<Pair<Double, Double>> { it.first }.thenBy { it.second })
        if (sorted.size < 3) return sorted

        fun cross(o: Pair<Double, Double>, a: Pair<Double, Double>, b: Pair<Double, Double>): Double =
            (a.first - o.first) * (b.second - o.second) - (a.second - o.second) * (b.first - o.first)

        val lower = mutableListOf<Pair<Double, Double>>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 1e-9) {
                lower.removeAt(lower.lastIndex)
            }
            lower.add(p)
        }

        val upper = mutableListOf<Pair<Double, Double>>()
        for (i in sorted.lastIndex downTo 0) {
            val p = sorted[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 1e-9) {
                upper.removeAt(upper.lastIndex)
            }
            upper.add(p)
        }

        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        return lower + upper
    }

    /**
     * Fits a Total-Least-Squares (3x3 Jacobi eigensolver) best-fit plane to [points].
     * When [referencePlane] is supplied and within 25° of the fitted normal, aligns with
     * [referencePlane] for ARCore plane consistency.
     */
    fun fitBestFitPlane3D(
        points: List<Point3D>,
        referencePlane: Plane3D? = null
    ): Plane3D? {
        val n = points.size
        if (n < 3) return null

        var cx = 0.0
        var cy = 0.0
        var cz = 0.0
        for (p in points) {
            cx += p.x
            cy += p.y
            cz += p.z
        }
        cx /= n
        cy /= n
        cz /= n

        var nx: Double
        var ny: Double
        var nz: Double

        if (n == 3) {
            val ax = points[1].x - points[0].x
            val ay = points[1].y - points[0].y
            val az = points[1].z - points[0].z
            val bx = points[2].x - points[0].x
            val by = points[2].y - points[0].y
            val bz = points[2].z - points[0].z
            val crossX = ay * bz - az * by
            val crossY = az * bx - ax * bz
            val crossZ = ax * by - ay * bx
            val len = sqrt(crossX * crossX + crossY * crossY + crossZ * crossZ)
            if (!len.isFinite() || len < 1e-8) return null
            nx = crossX / len
            ny = crossY / len
            nz = crossZ / len
        } else {
            var a00 = 0.0; var a01 = 0.0; var a02 = 0.0
            var a11 = 0.0; var a12 = 0.0; var a22 = 0.0
            for (p in points) {
                val dx = p.x - cx
                val dy = p.y - cy
                val dz = p.z - cz
                a00 += dx * dx
                a01 += dx * dy
                a02 += dx * dz
                a11 += dy * dy
                a12 += dy * dz
                a22 += dz * dz
            }

            var v00 = 1.0; var v01 = 0.0; var v02 = 0.0
            var v10 = 0.0; var v11 = 1.0; var v12 = 0.0
            var v20 = 0.0; var v21 = 0.0; var v22 = 1.0

            for (sweep in 0 until 16) {
                val abs01 = abs(a01); val abs02 = abs(a02); val abs12 = abs(a12)
                if (abs01 <= 1e-14 && abs02 <= 1e-14 && abs12 <= 1e-14) break

                if (abs01 > 1e-14) {
                    val tau = (a11 - a00) / (2.0 * a01)
                    val t = if (tau >= 0.0) 1.0 / (tau + sqrt(1.0 + tau * tau)) else -1.0 / (-tau + sqrt(1.0 + tau * tau))
                    val c = 1.0 / sqrt(1.0 + t * t)
                    val s = t * c
                    val na00 = c * c * a00 - 2.0 * s * c * a01 + s * s * a11
                    val na11 = s * s * a00 + 2.0 * s * c * a01 + c * c * a11
                    val na02 = c * a02 - s * a12
                    val na12 = s * a02 + c * a12
                    a00 = na00; a11 = na11; a01 = 0.0; a02 = na02; a12 = na12
                    val nv00 = c * v00 - s * v01; val nv01 = s * v00 + c * v01
                    val nv10 = c * v10 - s * v11; val nv11 = s * v10 + c * v11
                    val nv20 = c * v20 - s * v21; val nv21 = s * v20 + c * v21
                    v00 = nv00; v01 = nv01; v10 = nv10; v11 = nv11; v20 = nv20; v21 = nv21
                }
                if (abs(a02) > 1e-14) {
                    val tau = (a22 - a00) / (2.0 * a02)
                    val t = if (tau >= 0.0) 1.0 / (tau + sqrt(1.0 + tau * tau)) else -1.0 / (-tau + sqrt(1.0 + tau * tau))
                    val c = 1.0 / sqrt(1.0 + t * t)
                    val s = t * c
                    val na00 = c * c * a00 - 2.0 * s * c * a02 + s * s * a22
                    val na22 = s * s * a00 + 2.0 * s * c * a02 + c * c * a22
                    val na01 = c * a01 - s * a12
                    val na12 = s * a01 + c * a12
                    a00 = na00; a22 = na22; a02 = 0.0; a01 = na01; a12 = na12
                    val nv00 = c * v00 - s * v02; val nv02 = s * v00 + c * v02
                    val nv10 = c * v10 - s * v12; val nv12 = s * v10 + c * v12
                    val nv20 = c * v20 - s * v22; val nv22 = s * v20 + c * v22
                    v00 = nv00; v02 = nv02; v10 = nv10; v12 = nv12; v20 = nv20; v22 = nv22
                }
                if (abs(a12) > 1e-14) {
                    val tau = (a22 - a11) / (2.0 * a12)
                    val t = if (tau >= 0.0) 1.0 / (tau + sqrt(1.0 + tau * tau)) else -1.0 / (-tau + sqrt(1.0 + tau * tau))
                    val c = 1.0 / sqrt(1.0 + t * t)
                    val s = t * c
                    val na11 = c * c * a11 - 2.0 * s * c * a12 + s * s * a22
                    val na22 = s * s * a11 + 2.0 * s * c * a12 + c * c * a22
                    val na01 = c * a01 - s * a02
                    val na02 = s * a01 + c * a02
                    a11 = na11; a22 = na22; a12 = 0.0; a01 = na01; a02 = na02
                    val nv01 = c * v01 - s * v02; val nv02 = s * v01 + c * v02
                    val nv11 = c * v11 - s * v12; val nv12 = s * v11 + c * v12
                    val nv21 = c * v21 - s * v22; val nv22 = s * v21 + c * v22
                    v01 = nv01; v02 = nv02; v11 = nv11; v12 = nv12; v21 = nv21; v22 = nv22
                }
            }

            if (a00 <= a11 && a00 <= a22) {
                nx = v00; ny = v10; nz = v20
            } else if (a11 <= a00 && a11 <= a22) {
                nx = v01; ny = v11; nz = v21
            } else {
                nx = v02; ny = v12; nz = v22
            }

            val len = sqrt(nx * nx + ny * ny + nz * nz)
            if (!len.isFinite() || len < 1e-8) return null
            nx /= len; ny /= len; nz /= len
        }

        if (referencePlane != null) {
            val rLen = sqrt(
                referencePlane.nx * referencePlane.nx +
                    referencePlane.ny * referencePlane.ny +
                    referencePlane.nz * referencePlane.nz
            )
            if (rLen > 1e-8) {
                val rnx = referencePlane.nx / rLen
                val rny = referencePlane.ny / rLen
                val rnz = referencePlane.nz / rLen
                val dot = nx * rnx + ny * rny + nz * rnz
                if (abs(dot) >= COS_25_DEG) {
                    val distToRefOrigin =
                        (cx - referencePlane.px) * rnx +
                            (cy - referencePlane.py) * rny +
                            (cz - referencePlane.pz) * rnz
                    return if (abs(distToRefOrigin) <= 0.04) {
                        Plane3D(referencePlane.px, referencePlane.py, referencePlane.pz, rnx, rny, rnz)
                    } else {
                        Plane3D(cx, cy, cz, rnx, rny, rnz)
                    }
                } else if (dot < 0.0) {
                    nx = -nx; ny = -ny; nz = -nz
                }
            }
        } else {
            if (ny < 0.0 || (abs(ny) < 1e-6 && nz < 0.0)) {
                nx = -nx; ny = -ny; nz = -nz
            }
        }

        return Plane3D(cx, cy, cz, nx, ny, nz)
    }

    private fun buildPlaneBasis(plane: Plane3D): Pair<DoubleArray, DoubleArray> {
        val refX: Double
        val refY: Double
        val refZ: Double
        if (abs(plane.ny) < 0.9) {
            refX = 0.0; refY = 1.0; refZ = 0.0
        } else {
            refX = 1.0; refY = 0.0; refZ = 0.0
        }
        val dot = plane.nx * refX + plane.ny * refY + plane.nz * refZ
        var ux = refX - plane.nx * dot
        var uy = refY - plane.ny * dot
        var uz = refZ - plane.nz * dot
        val uLen = sqrt(ux * ux + uy * uy + uz * uz).coerceAtLeast(1e-9)
        ux /= uLen; uy /= uLen; uz /= uLen

        // v = normal x u -> right-handed (u x v = normal)
        val vx = plane.ny * uz - plane.nz * uy
        val vy = plane.nz * ux - plane.nx * uz
        val vz = plane.nx * uy - plane.ny * ux
        return Pair(doubleArrayOf(ux, uy, uz), doubleArrayOf(vx, vy, vz))
    }

    private fun perpendicularDistance2D(
        p: PixelPoint2D,
        a: PixelPoint2D,
        b: PixelPoint2D
    ): Double {
        val dx = (b.x - a.x).toDouble()
        val dy = (b.y - a.y).toDouble()
        val len = hypot(dx, dy)
        if (len < 1e-7) return hypot((p.x - a.x).toDouble(), (p.y - a.y).toDouble())
        val cross = abs((p.x - a.x) * dy - (p.y - a.y) * dx)
        return cross / len
    }

    private fun dedupeConsecutive2D(
        points: List<PixelPoint2D>,
        minDistancePx: Float
    ): List<PixelPoint2D> {
        if (points.isEmpty()) return emptyList()
        val out = mutableListOf<PixelPoint2D>()
        val minSq = minDistancePx * minDistancePx
        for (p in points) {
            if (!p.x.isFinite() || !p.y.isFinite()) continue
            if (out.isEmpty()) {
                out.add(p)
            } else {
                val last = out.last()
                val dx = p.x - last.x
                val dy = p.y - last.y
                if (dx * dx + dy * dy >= minSq) {
                    out.add(p)
                }
            }
        }
        if (out.size > 1) {
            val first = out.first()
            val last = out.last()
            val dx = first.x - last.x
            val dy = first.y - last.y
            if (dx * dx + dy * dy < minSq) {
                out.removeAt(out.lastIndex)
            }
        }
        return out
    }

    private fun hypot(a: Double, b: Double): Double = sqrt(a * a + b * b)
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

    // Right-handed basis (U, N, W) where W = U x N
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

object CameraRayHelper {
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
