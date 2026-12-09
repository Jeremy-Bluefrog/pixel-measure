package com.example.logic.ar

import com.example.ui.viewmodel.Point3D
import kotlin.math.*

/**
 * 3D Bounding Box result with dimensions and volume.
 */
data class BoundingBoxResult(
    val minX: Double = 0.0,
    val maxX: Double = 0.0,
    val minY: Double = 0.0,
    val maxY: Double = 0.0,
    val minZ: Double = 0.0,
    val maxZ: Double = 0.0,
    val lengthX: Double = 0.0,
    val heightY: Double = 0.0,
    val widthZ: Double = 0.0,
    val volume: Double = 0.0,
    val surfaceArea: Double = 0.0
)

/**
 * 3D Circle estimation result (Center, Radius, Diameter, Circumference, Area).
 */
data class CircleResult(
    val center: Point3D,
    val radius: Double,
    val diameter: Double,
    val circumference: Double,
    val area: Double
)

/**
 * High-precision 3D mathematical calculation utilities for modern AR spatial measurements.
 */
object ArMath {

    /**
     * Exact Euclidean distance between two 3D points in meters.
     */
    fun distance(p1: Point3D, p2: Point3D): Double {
        val dx = p2.x - p1.x
        val dy = p2.y - p1.y
        val dz = p2.z - p1.z
        val rawDist = sqrt(dx * dx + dy * dy + dz * dz)
        if (rawDist.isNaN() || rawDist.isInfinite() || rawDist < 1e-7) return 0.0
        return rawDist
    }

    /**
     * Total length of a 3D polyline (chain of connected points) in meters.
     */
    fun polylineLength(points: List<Point3D>): Double {
        if (points.size < 2) return 0.0
        var total = 0.0
        for (i in 0 until points.size - 1) {
            total += distance(points[i], points[i + 1])
        }
        return total
    }

    /**
     * Checks if a 2D line segment (p1->p2) intersects with (p3->p4).
     * Excludes collinear overlapping endpoints.
     */
    private fun do2DSegmentsIntersect(
        p1x: Double, p1y: Double, p2x: Double, p2y: Double,
        p3x: Double, p3y: Double, p4x: Double, p4y: Double
    ): Boolean {
        fun ccw(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double {
            return (cy - ay) * (bx - ax) - (by - ay) * (cx - ax)
        }

        val ccw1 = ccw(p1x, p1y, p2x, p2y, p3x, p3y)
        val ccw2 = ccw(p1x, p1y, p2x, p2y, p4x, p4y)
        val ccw3 = ccw(p3x, p3y, p4x, p4y, p1x, p1y)
        val ccw4 = ccw(p3x, p3y, p4x, p4y, p2x, p2y)

        // Standard strict intersection check: opposite signs across both lines
        return ((ccw1 > 1e-7 && ccw2 < -1e-7) || (ccw1 < -1e-7 && ccw2 > 1e-7)) &&
               ((ccw3 > 1e-7 && ccw4 < -1e-7) || (ccw3 < -1e-7 && ccw4 > 1e-7))
    }

    /**
     * Detects if a 3D polygon has self-intersecting boundary edges (e.g., figure-8 or bow-tie shape)
     * when projected onto its best-fit 2D plane.
     */
    fun isPolygonSelfIntersecting(points: List<Point3D>): Boolean {
        if (points.size < 4) return false

        // Compute polygon normal vector to project onto 2D plane
        var totalVectorX = 0.0
        var totalVectorY = 0.0
        var totalVectorZ = 0.0

        val n = points.size
        for (i in 0 until n) {
            val pCurrent = points[i]
            val pNext = points[(i + 1) % n]
            totalVectorX += (pCurrent.y * pNext.z) - (pCurrent.z * pNext.y)
            totalVectorY += (pCurrent.z * pNext.x) - (pCurrent.x * pNext.z)
            totalVectorZ += (pCurrent.x * pNext.y) - (pCurrent.y * pNext.x)
        }

        val normalLength = sqrt(totalVectorX * totalVectorX + totalVectorY * totalVectorY + totalVectorZ * totalVectorZ)
        var nx = 0.0
        var ny = 0.0
        var nz = 0.0

        if (normalLength > 1e-6) {
            nx = totalVectorX / normalLength
            ny = totalVectorY / normalLength
            nz = totalVectorZ / normalLength
        } else {
            // Newell's cross product sum cancelled out (e.g., self-intersecting polygon with equal and opposite loops!)
            // Derive plane normal using any non-collinear vertices
            var found = false
            for (i in 0 until n - 1) {
                val v1x = points[i + 1].x - points[i].x
                val v1y = points[i + 1].y - points[i].y
                val v1z = points[i + 1].z - points[i].z
                for (j in (i + 2) until n) {
                    val v2x = points[j].x - points[i].x
                    val v2y = points[j].y - points[i].y
                    val v2z = points[j].z - points[i].z
                    val cx = v1y * v2z - v1z * v2y
                    val cy = v1z * v2x - v1x * v2z
                    val cz = v1x * v2y - v1y * v2x
                    val len = sqrt(cx * cx + cy * cy + cz * cz)
                    if (len > 1e-6) {
                        nx = cx / len
                        ny = cy / len
                        nz = cz / len
                        found = true
                        break
                    }
                }
                if (found) break
            }
            if (!found) return false // All points collinear in 3D
        }

        val (arbitraryX, arbitraryY, arbitraryZ) = if (abs(ny) < 0.9) Triple(0.0, 1.0, 0.0) else Triple(1.0, 0.0, 0.0)
        val dot = nx * arbitraryX + ny * arbitraryY + nz * arbitraryZ
        val ux = arbitraryX - nx * dot
        val uy = arbitraryY - ny * dot
        val uz = arbitraryZ - nz * dot
        val uLen = sqrt(ux * ux + uy * uy + uz * uz)
        if (uLen < 1e-6) return false

        val u1x = ux / uLen
        val u1y = uy / uLen
        val u1z = uz / uLen

        val v1x = ny * u1z - nz * u1y
        val v1y = nz * u1x - nx * u1z
        val v1z = nx * u1y - ny * u1x

        // Project all points to 2D coordinates (U, V)
        val uCoords = DoubleArray(n)
        val vCoords = DoubleArray(n)
        for (i in 0 until n) {
            val p = points[i]
            uCoords[i] = p.x * u1x + p.y * u1y + p.z * u1z
            vCoords[i] = p.x * v1x + p.y * v1y + p.z * v1z
        }

        // Test every pair of non-adjacent edges (i, i+1) and (j, j+1)
        for (i in 0 until n) {
            val iNext = (i + 1) % n
            for (j in i + 1 until n) {
                val jNext = (j + 1) % n
                // Skip adjacent edges that share an endpoint
                if (i == j || iNext == j || (i == 0 && jNext == 0) || i == jNext) continue

                if (do2DSegmentsIntersect(
                        uCoords[i], vCoords[i], uCoords[iNext], vCoords[iNext],
                        uCoords[j], vCoords[j], uCoords[jNext], vCoords[jNext]
                    )
                ) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * High-precision 3D polygon area using cross-product sum and planar 2D projection in meters².
     * Protected against degenerate collinear shapes, self-intersections, and negative results.
     */
    fun polygonArea(points: List<Point3D>): Double {
        if (points.size < 3) return 0.0

        val n = points.size
        // Subtract centroid first to prevent catastrophic floating-point cancellation far from world origin
        var meanX = 0.0
        var meanY = 0.0
        var meanZ = 0.0
        for (i in 0 until n) {
            val p = points[i]
            meanX += p.x
            meanY += p.y
            meanZ += p.z
        }
        meanX /= n
        meanY /= n
        meanZ /= n

        // 1. Centroid-relative Cross product vector sum area estimation (Newell's vector area)
        var totalVectorX = 0.0
        var totalVectorY = 0.0
        var totalVectorZ = 0.0

        for (i in 0 until n) {
            val pCurrent = points[i]
            val pNext = points[(i + 1) % n]

            val cx0 = pCurrent.x - meanX
            val cy0 = pCurrent.y - meanY
            val cz0 = pCurrent.z - meanZ
            val cx1 = pNext.x - meanX
            val cy1 = pNext.y - meanY
            val cz1 = pNext.z - meanZ

            val crossX = (cy0 * cz1) - (cz0 * cy1)
            val crossY = (cz0 * cx1) - (cx0 * cz1)
            val crossZ = (cx0 * cy1) - (cy0 * cx1)

            totalVectorX += crossX
            totalVectorY += crossY
            totalVectorZ += crossZ
        }

        val normalLength = sqrt(
            totalVectorX * totalVectorX +
            totalVectorY * totalVectorY +
            totalVectorZ * totalVectorZ
        )
        if (normalLength.isNaN() || normalLength < 1e-8) return 0.0
        val crossArea3d = 0.5 * normalLength

        // 2. Orthonormal 2D basis projection area (Green's theorem on best-fit plane)
        val nx = totalVectorX / normalLength
        val ny = totalVectorY / normalLength
        val nz = totalVectorZ / normalLength

        // Construct 2D plane orthonormal basis vectors (U, V) robustly for any plane orientation
        val (arbitraryX, arbitraryY, arbitraryZ) = if (abs(ny) < 0.9) {
            Triple(0.0, 1.0, 0.0)
        } else {
            Triple(1.0, 0.0, 0.0)
        }

        // Gram-Schmidt orthogonalization: U = arbitrary - N * (N . arbitrary)
        val dot = nx * arbitraryX + ny * arbitraryY + nz * arbitraryZ
        val ux = arbitraryX - nx * dot
        val uy = arbitraryY - ny * dot
        val uz = arbitraryZ - nz * dot
        val uLen = sqrt(ux * ux + uy * uy + uz * uz)

        if (uLen > 1e-6) {
            val u1x = ux / uLen
            val u1y = uy / uLen
            val u1z = uz / uLen

            val v1x = ny * u1z - nz * u1y
            val v1y = nz * u1x - nx * u1z
            val v1z = nx * u1y - ny * u1x

            // Project centroid-relative 3D points to 2D plane coordinates
            var shoelaceArea = 0.0
            for (i in 0 until n) {
                val p1 = points[i]
                val p2 = points[(i + 1) % n]

                val p1x = p1.x - meanX; val p1y = p1.y - meanY; val p1z = p1.z - meanZ
                val p2x = p2.x - meanX; val p2y = p2.y - meanY; val p2z = p2.z - meanZ

                val u1 = p1x * u1x + p1y * u1y + p1z * u1z
                val v1 = p1x * v1x + p1y * v1y + p1z * v1z

                val u2 = p2x * u1x + p2y * u1y + p2z * u1z
                val v2 = p2x * v1x + p2y * v1y + p2z * v1z

                shoelaceArea += (u1 * v2 - u2 * v1)
            }
            val shoelaceArea2d = abs(shoelaceArea) * 0.5
            val finalArea = if (abs(shoelaceArea2d - crossArea3d) < 0.05 * crossArea3d) {
                crossArea3d
            } else {
                max(crossArea3d, shoelaceArea2d)
            }
            return if (finalArea.isNaN() || finalArea.isInfinite()) 0.0 else max(0.0, finalArea)
        }

        return if (crossArea3d.isNaN() || crossArea3d.isInfinite()) 0.0 else max(0.0, crossArea3d)
    }

    /**
     * 3D Bounding box and envelope volume computation.
     */
    fun calculateBoundingBox(points: List<Point3D>): BoundingBoxResult {
        if (points.isEmpty()) return BoundingBoxResult()
        if (points.size == 1) {
            val p = points[0]
            return BoundingBoxResult(
                minX = p.x, maxX = p.x,
                minY = p.y, maxY = p.y,
                minZ = p.z, maxZ = p.z,
                lengthX = 0.0, heightY = 0.0, widthZ = 0.0,
                volume = 0.0, surfaceArea = 0.0
            )
        }

        var minX = points[0].x
        var maxX = points[0].x
        var minY = points[0].y
        var maxY = points[0].y
        var minZ = points[0].z
        var maxZ = points[0].z

        for (p in points) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
            if (p.z < minZ) minZ = p.z
            if (p.z > maxZ) maxZ = p.z
        }

        val lenX = abs(maxX - minX)
        val lenY = abs(maxY - minY)
        val lenZ = abs(maxZ - minZ)
        val vol = lenX * lenY * lenZ
        val area = 2.0 * (lenX * lenY + lenY * lenZ + lenZ * lenX)

        return BoundingBoxResult(
            minX = minX, maxX = maxX,
            minY = minY, maxY = maxY,
            minZ = minZ, maxZ = maxZ,
            lengthX = lenX, heightY = lenY, widthZ = lenZ,
            volume = vol, surfaceArea = area
        )
    }

    /**
     * Vertical height difference between two points (e.g. base point and top point) in meters.
     */
    fun verticalHeight(base: Point3D, top: Point3D): Double {
        return abs(top.y - base.y)
    }

    /**
     * Angle between two 3D vectors formed by (p1 -> p2) and (p2 -> p3) in degrees.
     */
    fun calculateAngleDegrees(p1: Point3D, vertex: Point3D, p3: Point3D): Double {
        val v1x = p1.x - vertex.x
        val v1y = p1.y - vertex.y
        val v1z = p1.z - vertex.z

        val v2x = p3.x - vertex.x
        val v2y = p3.y - vertex.y
        val v2z = p3.z - vertex.z

        val dot = v1x * v2x + v1y * v2y + v1z * v2z
        val mag1 = sqrt(v1x * v1x + v1y * v1y + v1z * v1z)
        val mag2 = sqrt(v2x * v2x + v2y * v2y + v2z * v2z)

        if (mag1 < 1e-6 || mag2 < 1e-6) return 0.0

        val cosVal = (dot / (mag1 * mag2)).coerceIn(-1.0, 1.0)
        return Math.toDegrees(acos(cosVal))
    }

    /**
     * Fit a 3D circle from 3 points on a plane.
     * Hardened against collinear points, flat triangles, and division-by-zero.
     */
    /**
     * Fit a 3D circle from 3 points on a plane using numerically well-conditioned
     * local vector cross-product circumcenter math (avoids Heron/origin cancellation).
     */
    fun fitCircle3Points(p1: Point3D, p2: Point3D, p3: Point3D): CircleResult? {
        val v1x = p2.x - p1.x
        val v1y = p2.y - p1.y
        val v1z = p2.z - p1.z
        val v2x = p3.x - p1.x
        val v2y = p3.y - p1.y
        val v2z = p3.z - p1.z

        val d1 = v1x * v1x + v1y * v1y + v1z * v1z // ||p2 - p1||^2
        val d2 = v2x * v2x + v2y * v2y + v2z * v2z // ||p3 - p1||^2
        val e23x = p3.x - p2.x
        val e23y = p3.y - p2.y
        val e23z = p3.z - p2.z
        val d23 = e23x * e23x + e23y * e23y + e23z * e23z

        val c = sqrt(d1)
        val b = sqrt(d2)
        val a = sqrt(d23)
        if (a < 1e-4 || b < 1e-4 || c < 1e-4) return null
        val maxEdge = max(a, max(b, c))

        // Cross product cVec = v1 x v2; ||cVec|| = 2 * triangleArea
        val crossX = v1y * v2z - v1z * v2y
        val crossY = v1z * v2x - v1x * v2z
        val crossZ = v1x * v2y - v1y * v2x
        val crossMagSq = crossX * crossX + crossY * crossY + crossZ * crossZ
        val crossMag = sqrt(crossMagSq)

        if (crossMag < 2e-4 * maxEdge * maxEdge || crossMag < 1e-4 * maxEdge) return null

        // Local offset u = ((d2 * (cVec x v1)) + (d1 * (v2 x cVec))) / (2 * ||cVec||^2)
        val cv1x = crossY * v1z - crossZ * v1y
        val cv1y = crossZ * v1x - crossX * v1z
        val cv1z = crossX * v1y - crossY * v1x

        val v2cx = v2y * crossZ - v2z * crossY
        val v2cy = v2z * crossX - v2x * crossZ
        val v2cz = v2x * crossY - v2y * crossX

        val denom = 2.0 * crossMagSq
        if (denom < 1e-12) return null

        val ux = (d2 * cv1x + d1 * v2cx) / denom
        val uy = (d2 * cv1y + d1 * v2cy) / denom
        val uz = (d2 * cv1z + d1 * v2cz) / denom

        val radius = sqrt(ux * ux + uy * uy + uz * uz)
        if (radius.isNaN() || radius.isInfinite() || radius > 50.0 || radius < 0.005) return null

        val cx = p1.x + ux
        val cy = p1.y + uy
        val cz = p1.z + uz
        if (cx.isNaN() || cy.isNaN() || cz.isNaN() || cx.isInfinite() || cy.isInfinite() || cz.isInfinite()) {
            return null
        }

        val diameter = radius * 2.0
        val circumference = 2.0 * Math.PI * radius
        val area = Math.PI * radius * radius
        val center = Point3D(cx, cy, cz, 0f, 0f, true, "圓心")
        return CircleResult(center, radius, diameter, circumference, area)
    }

    /**
     * Zero-allocation robust 3D sample centroid using component-wise median + MAD outlier rejection.
     * Rejects single-frame ARCore depth/plane spikes cleanly without biasing the centroid.
     *
     * @param count number of valid entries in [xs], [ys], [zs]
     * @param sortScratch temporary scratch array of size >= [count]
     * @param distScratch temporary scratch array of size >= [count]
     * @param outCentroidXYZ output array of size >= 3 receiving [x, y, z]
     * @return estimated standard error in meters (MAD-scaled / sqrt(inliers))
     */
    fun computeRobustSampleCentroid(
        xs: DoubleArray,
        ys: DoubleArray,
        zs: DoubleArray,
        count: Int,
        sortScratch: DoubleArray,
        distScratch: DoubleArray,
        outCentroidXYZ: DoubleArray
    ): Double {
        if (count <= 0) return 0.0
        if (count == 1) {
            outCentroidXYZ[0] = xs[0]
            outCentroidXYZ[1] = ys[0]
            outCentroidXYZ[2] = zs[0]
            return 0.003
        }

        fun medianOf(src: DoubleArray, n: Int): Double {
            System.arraycopy(src, 0, sortScratch, 0, n)
            for (i in 1 until n) {
                val key = sortScratch[i]
                var j = i - 1
                while (j >= 0 && sortScratch[j] > key) {
                    sortScratch[j + 1] = sortScratch[j]
                    j--
                }
                sortScratch[j + 1] = key
            }
            return if (n % 2 == 1) {
                sortScratch[n / 2]
            } else {
                0.5 * (sortScratch[n / 2 - 1] + sortScratch[n / 2])
            }
        }

        val medX = medianOf(xs, count)
        val medY = medianOf(ys, count)
        val medZ = medianOf(zs, count)

        for (i in 0 until count) {
            val dx = xs[i] - medX
            val dy = ys[i] - medY
            val dz = zs[i] - medZ
            distScratch[i] = sqrt(dx * dx + dy * dy + dz * dz)
        }
        val mad = medianOf(distScratch, count)
        val cutoff = max(0.0025, mad * 2.5)

        var sumX = 0.0
        var sumY = 0.0
        var sumZ = 0.0
        var inlierCount = 0
        var inlierVarSum = 0.0

        for (i in 0 until count) {
            val d = distScratch[i]
            if (d <= cutoff) {
                sumX += xs[i]
                sumY += ys[i]
                sumZ += zs[i]
                inlierVarSum += d * d
                inlierCount++
            }
        }

        if (inlierCount > 0) {
            outCentroidXYZ[0] = sumX / inlierCount
            outCentroidXYZ[1] = sumY / inlierCount
            outCentroidXYZ[2] = sumZ / inlierCount
            val rms = sqrt(inlierVarSum / inlierCount)
            return rms / sqrt(inlierCount.toDouble())
        }

        outCentroidXYZ[0] = medX
        outCentroidXYZ[1] = medY
        outCentroidXYZ[2] = medZ
        return mad
    }

    /**
     * Exact 3D ray-plane intersection. Writes `(hitX, hitY, hitZ, t)` into [outHitXYZT] (size >= 4)
     * and returns true if the ray hits in front of the ray origin within [minCosIncidence] and `[minT], [maxT]`.
     */
    fun rayPlaneIntersection(
        rayOriginX: Double,
        rayOriginY: Double,
        rayOriginZ: Double,
        rayDirX: Double,
        rayDirY: Double,
        rayDirZ: Double,
        planePointX: Double,
        planePointY: Double,
        planePointZ: Double,
        planeNormalX: Double,
        planeNormalY: Double,
        planeNormalZ: Double,
        minCosIncidence: Double = 0.15,
        minT: Double = 0.05,
        maxT: Double = 25.0,
        outHitXYZT: DoubleArray
    ): Boolean {
        if (outHitXYZT.size < 4) return false
        val denom = rayDirX * planeNormalX + rayDirY * planeNormalY + rayDirZ * planeNormalZ
        if (abs(denom) <= minCosIncidence) return false
        val t = ((planePointX - rayOriginX) * planeNormalX +
            (planePointY - rayOriginY) * planeNormalY +
            (planePointZ - rayOriginZ) * planeNormalZ) / denom
        if (t.isNaN() || t.isInfinite() || t < minT || t > maxT) return false
        outHitXYZT[0] = rayOriginX + t * rayDirX
        outHitXYZT[1] = rayOriginY + t * rayDirY
        outHitXYZT[2] = rayOriginZ + t * rayDirZ
        outHitXYZT[3] = t
        return true
    }

    /**
     * Midpoint between two 3D points.
     */
    fun midpoint(p1: Point3D, p2: Point3D): Point3D {
        return Point3D(
            x = (p1.x + p2.x) / 2.0,
            y = (p1.y + p2.y) / 2.0,
            z = (p1.z + p2.z) / 2.0,
            label = "",
            isArPrecision = true,
            anchor = null
        )
    }

    /**
     * Advanced Continuous Sigmoid Adaptive EMA Filter with Hermite Deadband.
     * Eliminates discrete threshold steps to achieve C1-continuous silky tracking response:
     * - Quadratic deadband (< 3.0mm): zero vibration and rock-solid hold on target.
     * - Continuous Hill-sigmoid transition: smooth acceleration from micro-adjustment to rapid panning.
     * - Instantaneous zero-lag tracking (> 12cm) during fast camera movement.
     */
    fun filterJitterEMA(previous: Point3D?, current: Point3D, snapDistanceThreshold: Double = 0.12): Point3D {
        if (previous == null) return current
        if (!isPointValid(current)) return previous

        val d = distance(previous, current)
        if (d.isNaN() || d.isInfinite()) return current

        // Quad-tier anti-jitter filter with true zero-drift deadband:
        // 1. Holding still (< 3.0mm): complete zero-drift deadband lock (stops hand tremor buzzing)
        if (d < 0.0030) {
            return previous
        }

        // 2. Micro-aiming adjustment (3.0mm .. 35mm): gentle, silky smooth interpolation
        // 3. Normal motion (35mm .. 80mm): responsive smoothstep tracking
        // 4. Fast sweeping (> 80mm): instantaneous zero-lag response
        val minAlpha = 0.08
        val maxAlpha = 0.96
        val d0 = 0.035 // 35mm characteristic transition distance

        val t = ((d - 0.0030) / (d0 - 0.0030)).coerceIn(0.0, 1.0)
        val alphaScale = t * t * (3.0 - 2.0 * t)
        val finalAlpha = minAlpha + (maxAlpha - minAlpha) * alphaScale

        val smoothedX = previous.x * (1.0 - finalAlpha) + current.x * finalAlpha
        val smoothedY = previous.y * (1.0 - finalAlpha) + current.y * finalAlpha
        val smoothedZ = previous.z * (1.0 - finalAlpha) + current.z * finalAlpha

        return current.copy(
            x = smoothedX,
            y = smoothedY,
            z = smoothedZ
        )
    }

    /**
     * Validate that 3D coordinates are valid finite numbers within a realistic measuring range (0.02m to 40.0m).
     */
    fun isPointValid(point: Point3D): Boolean {
        if (point.x.isNaN() || point.y.isNaN() || point.z.isNaN()) return false
        if (point.x.isInfinite() || point.y.isInfinite() || point.z.isInfinite()) return false
        val distSq = point.x * point.x + point.y * point.y + point.z * point.z
        return distSq in 0.0004..1600.0 // 0.02m to 40.0m
    }

    /**
     * Check if live point can magnetically snap and auto-follow an existing vertex,
     * line segment midpoint, or segment edge within [snapThresholdMeters],
     * with hysteresis and soft-magnetic potential well attraction to maintain auto-follow lock.
     */
    fun findVertexSnap(
        livePoint: Point3D,
        existingPoints: List<Point3D>,
        snapThresholdMeters: Double = 0.075,
        isCurrentlySnapped: Boolean = false
    ): Point3D? {
        if (existingPoints.isEmpty()) return null

        val effectiveThreshold = if (isCurrentlySnapped) snapThresholdMeters * 1.65 else snapThresholdMeters
        var bestVertex: Point3D? = null
        var bestType = 0 // 0 = none, 1 = vertex, 2 = midpoint, 3 = edge
        var bestX = 0.0
        var bestY = 0.0
        var bestZ = 0.0
        var minD = effectiveThreshold

        val lx = livePoint.x
        val ly = livePoint.y
        val lz = livePoint.z

        // 1. Existing Node / Corner Vertex Snap (Highest Priority)
        for (i in existingPoints.indices) {
            val pt = existingPoints[i]
            val dx = lx - pt.x
            val dy = ly - pt.y
            val dz = lz - pt.z
            val dSq = dx * dx + dy * dy + dz * dz
            if (dSq < minD * minD) {
                val d = sqrt(dSq)
                if (d < minD) {
                    minD = d
                    bestVertex = pt
                    bestX = pt.x
                    bestY = pt.y
                    bestZ = pt.z
                    bestType = 1
                }
            }
        }

        // 2. Line Segment Midpoint & Edge Sliding Snap (Zero-Alloc inner loop)
        if (existingPoints.size >= 2) {
            for (i in 0 until existingPoints.size - 1 step 2) {
                val p1 = existingPoints[i]
                val p2 = existingPoints[i + 1]

                // Check Midpoint Snap (yields to Vertex snap priority)
                if (bestType != 1) {
                    val midX = (p1.x + p2.x) * 0.5
                    val midY = (p1.y + p2.y) * 0.5
                    val midZ = (p1.z + p2.z) * 0.5
                    val mdx = lx - midX
                    val mdy = ly - midY
                    val mdz = lz - midZ
                    val dMidSq = mdx * mdx + mdy * mdy + mdz * mdz
                    val midCutoff = minD * 0.90
                    if (dMidSq < midCutoff * midCutoff) {
                        minD = sqrt(dMidSq)
                        bestVertex = null
                        bestX = midX
                        bestY = midY
                        bestZ = midZ
                        bestType = 2
                    }
                }

                // Check Segment Edge Orthogonal Projection (yields to Vertex and Midpoint snaps)
                if (bestType == 0 || bestType == 3) {
                    val segDx = p2.x - p1.x
                    val segDy = p2.y - p1.y
                    val segDz = p2.z - p1.z
                    val segLenSq = segDx * segDx + segDy * segDy + segDz * segDz
                    if (segLenSq > 1e-6) {
                        val t = (((lx - p1.x) * segDx + (ly - p1.y) * segDy + (lz - p1.z) * segDz) / segLenSq).coerceIn(0.0, 1.0)
                        val projX = p1.x + t * segDx
                        val projY = p1.y + t * segDy
                        val projZ = p1.z + t * segDz
                        val pdx = lx - projX
                        val pdy = ly - projY
                        val pdz = lz - projZ
                        val dProjSq = pdx * pdx + pdy * pdy + pdz * pdz
                        val projCutoff = minD * 0.72
                        if (dProjSq < projCutoff * projCutoff) {
                            minD = sqrt(dProjSq)
                            bestVertex = null
                            bestX = projX
                            bestY = projY
                            bestZ = projZ
                            bestType = 3
                        }
                    }
                }
            }
        }

        if (bestType == 0) return null

        val candidateLabel = when (bestType) {
            2 -> "中點"
            3 -> "邊緣"
            else -> bestVertex?.label ?: ""
        }

        // 3. Apply Soft-Magnetic Gravitational Attraction Curve
        val innerLockRadius = 0.030
        return if (minD <= innerLockRadius || isCurrentlySnapped) {
            bestVertex ?: Point3D(bestX, bestY, bestZ, isArPrecision = true, label = candidateLabel)
        } else {
            val tNorm = ((minD - innerLockRadius) / (effectiveThreshold - innerLockRadius)).coerceIn(0.0, 1.0)
            val magneticPull = 1.0 - (tNorm * tNorm * (3.0 - 2.0 * tNorm))
            Point3D(
                x = lx * (1.0 - magneticPull) + bestX * magneticPull,
                y = ly * (1.0 - magneticPull) + bestY * magneticPull,
                z = lz * (1.0 - magneticPull) + bestZ * magneticPull,
                isArPrecision = true,
                label = candidateLabel
            )
        }
    }

    /**
     * Checks if a 4x4 matrix is non-null, has at least 16 elements, and is not all zeroes.
     */
    fun isMatrixValid(m: FloatArray?): Boolean {
        if (m == null || m.size < 16) return false
        return !(m[0] == 0f && m[5] == 0f && m[10] == 0f && m[15] == 0f)
    }

    /**
     * Project raw 3D world coordinates (X, Y, Z) to 2D screen pixel coordinates without object allocation.
     * Writes into outXY[0] and outXY[1]. Returns true if successfully projected in front of camera, false otherwise.
     */
    fun projectCoordsToScreen(
        wx: Double,
        wy: Double,
        wz: Double,
        viewMatrix: FloatArray,
        projectionMatrix: FloatArray,
        screenWidth: Int,
        screenHeight: Int,
        outXY: FloatArray,
        isHorizontallyMirrored: Boolean = false
    ): Boolean {
        if (viewMatrix.size < 16 || projectionMatrix.size < 16 || screenWidth <= 0 || screenHeight <= 0 || outXY.size < 2) {
            return false
        }

        // Fast reject uninitialized / all-zero matrices
        if (!isMatrixValid(viewMatrix) || !isMatrixValid(projectionMatrix)) {
            return false
        }

        val fx = wx.toFloat()
        val fy = wy.toFloat()
        val fz = wz.toFloat()

        // Multiply ViewMatrix * WorldPoint
        val vx = viewMatrix[0] * fx + viewMatrix[4] * fy + viewMatrix[8] * fz + viewMatrix[12]
        val vy = viewMatrix[1] * fx + viewMatrix[5] * fy + viewMatrix[9] * fz + viewMatrix[13]
        val vz = viewMatrix[2] * fx + viewMatrix[6] * fy + viewMatrix[10] * fz + viewMatrix[14]
        val vw = viewMatrix[3] * fx + viewMatrix[7] * fy + viewMatrix[11] * fz + viewMatrix[15]

        // Multiply ProjectionMatrix * ViewPoint
        val clipX = projectionMatrix[0] * vx + projectionMatrix[4] * vy + projectionMatrix[8] * vz + projectionMatrix[12] * vw
        val clipY = projectionMatrix[1] * vx + projectionMatrix[5] * vy + projectionMatrix[9] * vz + projectionMatrix[13] * vw
        val clipZ = projectionMatrix[2] * vx + projectionMatrix[6] * vy + projectionMatrix[10] * vz + projectionMatrix[14] * vw
        val clipW = projectionMatrix[3] * vx + projectionMatrix[7] * vy + projectionMatrix[11] * vz + projectionMatrix[15] * vw

        if (clipW <= 0.001f || clipW.isNaN() || clipW.isInfinite()) {
            return false
        }

        val invW = 1.0f / clipW
        val ndcX = clipX * invW
        val ndcY = clipY * invW
        val ndcZ = clipZ * invW

        if (ndcX.isNaN() || ndcY.isNaN() || ndcZ.isNaN() || ndcX.isInfinite() || ndcY.isInfinite() || ndcZ.isInfinite()) {
            return false
        }

        // Clip near/far plane depth with safe margin
        if (ndcZ < -1.2f || ndcZ > 1.2f) {
            return false
        }

        val rawScreenX = (ndcX + 1.0f) * 0.5f * screenWidth
        val screenX = if (isHorizontallyMirrored) screenWidth - rawScreenX else rawScreenX

        // Automatically adapt to both Vulkan (m[5] < 0) and OpenGL/ARCore (m[5] > 0) NDC conventions:
        // Ensures 3D points higher in space are always correctly rendered in the upper half of screen
        val screenY = if (projectionMatrix[5] < 0f) {
            (ndcY + 1.0f) * 0.5f * screenHeight
        } else {
            (1.0f - ndcY) * 0.5f * screenHeight
        }

        if (screenX.isNaN() || screenY.isNaN() || screenX.isInfinite() || screenY.isInfinite()) {
            return false
        }

        val maxMarginX = screenWidth * 3f
        val maxMarginY = screenHeight * 3f
        if (screenX < -maxMarginX || screenX > screenWidth + maxMarginX ||
            screenY < -maxMarginY || screenY > screenHeight + maxMarginY) {
            return false
        }

        outXY[0] = screenX
        outXY[1] = screenY
        return true
    }

    /**
     * In-place zero-allocation 3D world to 2D screen projection.
     * Writes resulting (screenX, screenY) into [outScreenPos] at indices [outOffset] and [outOffset + 1].
     * Returns true if successfully projected and within visible bounds; false otherwise.
     */
    fun projectWorldToScreenInPlace(
        worldPoint: Point3D,
        viewMatrix: FloatArray,
        projectionMatrix: FloatArray,
        screenWidth: Int,
        screenHeight: Int,
        outScreenPos: FloatArray,
        outOffset: Int = 0,
        isHorizontallyMirrored: Boolean = false
    ): Boolean {
        if (outOffset == 0) {
            return projectCoordsToScreen(
                worldPoint.x,
                worldPoint.y,
                worldPoint.z,
                viewMatrix,
                projectionMatrix,
                screenWidth,
                screenHeight,
                outScreenPos,
                isHorizontallyMirrored
            )
        }
        val temp = FloatArray(2)
        if (projectCoordsToScreen(worldPoint.x, worldPoint.y, worldPoint.z, viewMatrix, projectionMatrix, screenWidth, screenHeight, temp, isHorizontallyMirrored)) {
            if (outScreenPos.size >= outOffset + 2) {
                outScreenPos[outOffset] = temp[0]
                outScreenPos[outOffset + 1] = temp[1]
                return true
            }
        }
        return false
    }

    /**
     * Projects a 3D point in world coordinates onto the 2D screen coordinate system.
     */
    fun projectWorldToScreen(
        worldPoint: Point3D,
        viewMatrix: FloatArray,
        projectionMatrix: FloatArray,
        screenWidth: Int,
        screenHeight: Int,
        isHorizontallyMirrored: Boolean = false
    ): Pair<Float, Float>? {
        val buffer = FloatArray(2)
        if (projectCoordsToScreen(worldPoint.x, worldPoint.y, worldPoint.z, viewMatrix, projectionMatrix, screenWidth, screenHeight, buffer, isHorizontallyMirrored)) {
            return Pair(buffer[0], buffer[1])
        }
        return null
    }

    /**
     * Fits a 3D circle using two antipodal diameter points [p1] and [p2].
     */
    fun fitCircle2Points(p1: Point3D, p2: Point3D): CircleResult? {
        val diameter = distance(p1, p2)
        if (diameter < 0.01 || diameter > 100.0 || diameter.isNaN() || diameter.isInfinite()) return null
        val radius = diameter * 0.5
        val center = Point3D(
            x = (p1.x + p2.x) * 0.5,
            y = (p1.y + p2.y) * 0.5,
            z = (p1.z + p2.z) * 0.5,
            label = "圓心",
            isArPrecision = true
        )
        return CircleResult(
            center = center,
            radius = radius,
            diameter = diameter,
            circumference = 2.0 * Math.PI * radius,
            area = Math.PI * radius * radius
        )
    }

    /**
     * Extracts a normalized 3D surface normal (local +Y rotated by unit quaternion) into [outNormal] (size >= 3).
     * Optionally flips the normal so it points toward [cameraToHitDir] (i.e. dot(normal, camPos - hitPos) >= 0).
     */
    fun extractSurfaceNormalFromQuaternion(
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float,
        outNormal: FloatArray,
        towardCamX: Float = 0f,
        towardCamY: Float = 0f,
        towardCamZ: Float = 0f,
        orientTowardCamera: Boolean = false
    ) {
        if (outNormal.size < 3) return
        val qxd = qx.toDouble()
        val qyd = qy.toDouble()
        val qzd = qz.toDouble()
        val qwd = qw.toDouble()

        var nx = 2.0 * (qxd * qyd - qwd * qzd)
        var ny = 1.0 - 2.0 * (qxd * qxd + qzd * qzd)
        var nz = 2.0 * (qyd * qzd + qwd * qxd)

        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len < 1e-6 || len.isNaN() || len.isInfinite()) {
            outNormal[0] = 0f
            outNormal[1] = 1f
            outNormal[2] = 0f
            return
        }
        nx /= len
        ny /= len
        nz /= len

        if (orientTowardCamera) {
            val dot = nx * towardCamX + ny * towardCamY + nz * towardCamZ
            if (dot < 0.0) {
                nx = -nx
                ny = -ny
                nz = -nz
            }
        }

        outNormal[0] = nx.toFloat()
        outNormal[1] = ny.toFloat()
        outNormal[2] = nz.toFloat()
    }

    /**
     * Builds a right-handed orthonormal basis (N, U, V) in 3D space without heap allocations.
     * Writes 9 doubles into [outBasis]: [nx, ny, nz, ux, uy, uz, vx, vy, vz].
     * Defaults cleanly to world horizontal plane N=(0, 1, 0), U=(1, 0, 0), V=(0, 0, -1) if input normal is degenerate.
     */
    fun buildOrthonormalBasis(
        nxIn: Double,
        nyIn: Double,
        nzIn: Double,
        outBasis: DoubleArray
    ): Boolean {
        if (outBasis.size < 9) return false
        val len = sqrt(nxIn * nxIn + nyIn * nyIn + nzIn * nzIn)
        val nx: Double
        val ny: Double
        val nz: Double
        if (len < 1e-6 || len.isNaN() || len.isInfinite()) {
            nx = 0.0
            ny = 1.0
            nz = 0.0
        } else {
            nx = nxIn / len
            ny = nyIn / len
            nz = nzIn / len
        }

        // Choose stable world reference axis: keep U horizontal when normal is vertical/tilted
        val refX: Double
        val refY: Double
        val refZ: Double
        if (abs(ny) < 0.92) {
            refX = 0.0; refY = 1.0; refZ = 0.0
        } else {
            refX = 0.0; refY = 0.0; refZ = 1.0
        }

        // U = normalize(N x ref)
        var ux = ny * refZ - nz * refY
        var uy = nz * refX - nx * refZ
        var uz = nx * refY - ny * refX
        val uLen = sqrt(ux * ux + uy * uy + uz * uz)
        if (uLen < 1e-6) {
            outBasis[0] = 0.0; outBasis[1] = 1.0; outBasis[2] = 0.0
            outBasis[3] = 1.0; outBasis[4] = 0.0; outBasis[5] = 0.0
            outBasis[6] = 0.0; outBasis[7] = 0.0; outBasis[8] = -1.0
            return true
        }
        ux /= uLen
        uy /= uLen
        uz /= uLen

        // V = N x U
        val vx = ny * uz - nz * uy
        val vy = nz * ux - nx * uz
        val vz = nx * uy - ny * ux

        outBasis[0] = nx; outBasis[1] = ny; outBasis[2] = nz
        outBasis[3] = ux; outBasis[4] = uy; outBasis[5] = uz
        outBasis[6] = vx; outBasis[7] = vy; outBasis[8] = vz
        return true
    }

    /**
     * Computes the exact plane normal and orthonormal basis (N, U, V) from 3 non-collinear 3D points.
     * Writes 9 doubles into [outBasis]. Returns false if the points are collinear or degenerate.
     */
    fun computePlaneNormal3Points(
        p1: Point3D,
        p2: Point3D,
        p3: Point3D,
        outBasis: DoubleArray
    ): Boolean {
        if (outBasis.size < 9) return false
        val v1x = p2.x - p1.x
        val v1y = p2.y - p1.y
        val v1z = p2.z - p1.z
        val v2x = p3.x - p1.x
        val v2y = p3.y - p1.y
        val v2z = p3.z - p1.z

        val cx = v1y * v2z - v1z * v2y
        val cy = v1z * v2x - v1x * v2z
        val cz = v1x * v2y - v1y * v2x
        val crossMag = sqrt(cx * cx + cy * cy + cz * cz)
        val e1 = sqrt(v1x * v1x + v1y * v1y + v1z * v1z)
        val e2 = sqrt(v2x * v2x + v2y * v2y + v2z * v2z)
        val maxEdge = max(e1, e2)
        if (maxEdge < 1e-4 || crossMag < 1e-4 * maxEdge) {
            return false
        }
        return buildOrthonormalBasis(cx, cy, cz, outBasis)
    }

    /**
     * Samples [segments] 3D world coordinates of a circle centered at ([cx], [cy], [cz])
     * with radius [radiusMeters] lying on the plane defined by [basis] ([nx, ny, nz, ux, uy, uz, vx, vy, vz]).
     * Zero heap allocations; writes into [outX], [outY], [outZ].
     */
    fun sampleCircle3DWorldCoords(
        cx: Double,
        cy: Double,
        cz: Double,
        radiusMeters: Double,
        basis: DoubleArray,
        segments: Int,
        outX: DoubleArray,
        outY: DoubleArray,
        outZ: DoubleArray,
        phaseOffsetRad: Double = 0.0
    ): Int {
        if (basis.size < 9 || segments < 3 || radiusMeters <= 0.0 ||
            outX.size < segments || outY.size < segments || outZ.size < segments
        ) {
            return 0
        }
        val ux = basis[3]; val uy = basis[4]; val uz = basis[5]
        val vx = basis[6]; val vy = basis[7]; val vz = basis[8]
        val step = (2.0 * Math.PI) / segments
        for (i in 0 until segments) {
            val theta = phaseOffsetRad + i * step
            val c = cos(theta) * radiusMeters
            val s = sin(theta) * radiusMeters
            outX[i] = cx + c * ux + s * vx
            outY[i] = cy + c * uy + s * vy
            outZ[i] = cz + c * uz + s * vz
        }
        return segments
    }

    /**
     * Zero-allocation 3D perspective circle projection onto 2D screen pixel buffers [outScreenX] and [outScreenY].
     * Uses [basis] ([nx, ny, nz, ux, uy, uz, vx, vy, vz]) so circles tilt realistically with any floor, wall, or tilted plane.
     * Returns [segments] if all vertices projected cleanly in front of the camera, or 0 if behind/invalid.
     */
    fun projectCircle3DToScreen(
        cx: Double,
        cy: Double,
        cz: Double,
        radiusMeters: Double,
        basis: DoubleArray,
        segments: Int,
        viewMatrix: FloatArray,
        projectionMatrix: FloatArray,
        screenWidth: Int,
        screenHeight: Int,
        outScreenX: FloatArray,
        outScreenY: FloatArray,
        scratchXY: FloatArray,
        isHorizontallyMirrored: Boolean = false,
        phaseOffsetRad: Double = 0.0
    ): Int {
        if (basis.size < 9 || segments < 3 || radiusMeters <= 1e-5 ||
            viewMatrix.size < 16 || projectionMatrix.size < 16 ||
            screenWidth <= 0 || screenHeight <= 0 ||
            outScreenX.size < segments || outScreenY.size < segments || scratchXY.size < 2 ||
            !isMatrixValid(viewMatrix) || !isMatrixValid(projectionMatrix)
        ) {
            return 0
        }

        val ux = basis[3]; val uy = basis[4]; val uz = basis[5]
        val vx = basis[6]; val vy = basis[7]; val vz = basis[8]
        val step = (2.0 * Math.PI) / segments

        for (i in 0 until segments) {
            val theta = phaseOffsetRad + i * step
            val c = cos(theta) * radiusMeters
            val s = sin(theta) * radiusMeters
            val wx = cx + c * ux + s * vx
            val wy = cy + c * uy + s * vy
            val wz = cz + c * uz + s * vz
            if (!projectCoordsToScreen(
                    wx = wx,
                    wy = wy,
                    wz = wz,
                    viewMatrix = viewMatrix,
                    projectionMatrix = projectionMatrix,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    outXY = scratchXY,
                    isHorizontallyMirrored = isHorizontallyMirrored
                )
            ) {
                return 0
            }
            outScreenX[i] = scratchXY[0]
            outScreenY[i] = scratchXY[1]
        }
        return segments
    }

    /**
     * Zero-allocation 3D perspective circle projection that also outputs camera-forward depth (`clipW` meters)
     * per vertex into [outClipW] and `[minClipW, maxClipW]` into [outDepthBounds] (size >= 2).
     * Enables real 3D perspective width, atmospheric attenuation, and specular rim shading on near vs far arcs.
     */
    fun projectCircle3DWithDepthToScreen(
        cx: Double,
        cy: Double,
        cz: Double,
        radiusMeters: Double,
        basis: DoubleArray,
        segments: Int,
        viewMatrix: FloatArray,
        projectionMatrix: FloatArray,
        screenWidth: Int,
        screenHeight: Int,
        outScreenX: FloatArray,
        outScreenY: FloatArray,
        outClipW: FloatArray,
        outDepthBounds: FloatArray,
        isHorizontallyMirrored: Boolean = false,
        phaseOffsetRad: Double = 0.0
    ): Int {
        if (basis.size < 9 || segments < 3 || radiusMeters <= 1e-5 ||
            viewMatrix.size < 16 || projectionMatrix.size < 16 ||
            screenWidth <= 0 || screenHeight <= 0 ||
            outScreenX.size < segments || outScreenY.size < segments ||
            outClipW.size < segments || outDepthBounds.size < 2 ||
            !isMatrixValid(viewMatrix) || !isMatrixValid(projectionMatrix)
        ) {
            return 0
        }

        val ux = basis[3]; val uy = basis[4]; val uz = basis[5]
        val vx = basis[6]; val vy = basis[7]; val vz = basis[8]
        val step = (2.0 * Math.PI) / segments
        val flipY = projectionMatrix[5] < 0f
        val maxMarginX = screenWidth * 3f
        val maxMarginY = screenHeight * 3f

        var minW = Float.MAX_VALUE
        var maxW = -Float.MAX_VALUE

        for (i in 0 until segments) {
            val theta = phaseOffsetRad + i * step
            val c = cos(theta) * radiusMeters
            val s = sin(theta) * radiusMeters
            val fx = (cx + c * ux + s * vx).toFloat()
            val fy = (cy + c * uy + s * vy).toFloat()
            val fz = (cz + c * uz + s * vz).toFloat()

            val viewX = viewMatrix[0] * fx + viewMatrix[4] * fy + viewMatrix[8] * fz + viewMatrix[12]
            val viewY = viewMatrix[1] * fx + viewMatrix[5] * fy + viewMatrix[9] * fz + viewMatrix[13]
            val viewZ = viewMatrix[2] * fx + viewMatrix[6] * fy + viewMatrix[10] * fz + viewMatrix[14]
            val viewW = viewMatrix[3] * fx + viewMatrix[7] * fy + viewMatrix[11] * fz + viewMatrix[15]

            val clipX = projectionMatrix[0] * viewX + projectionMatrix[4] * viewY + projectionMatrix[8] * viewZ + projectionMatrix[12] * viewW
            val clipY = projectionMatrix[1] * viewX + projectionMatrix[5] * viewY + projectionMatrix[9] * viewZ + projectionMatrix[13] * viewW
            val clipZ = projectionMatrix[2] * viewX + projectionMatrix[6] * viewY + projectionMatrix[10] * viewZ + projectionMatrix[14] * viewW
            val clipW = projectionMatrix[3] * viewX + projectionMatrix[7] * viewY + projectionMatrix[11] * viewZ + projectionMatrix[15] * viewW

            if (clipW <= 0.001f || !clipW.isFinite()) return 0
            val invW = 1.0f / clipW
            val ndcX = clipX * invW
            val ndcY = clipY * invW
            val ndcZ = clipZ * invW
            if (!ndcX.isFinite() || !ndcY.isFinite() || !ndcZ.isFinite() || ndcZ < -1.2f || ndcZ > 1.2f) {
                return 0
            }

            val rawScreenX = (ndcX + 1.0f) * 0.5f * screenWidth
            val screenX = if (isHorizontallyMirrored) screenWidth - rawScreenX else rawScreenX
            val screenY = if (flipY) (ndcY + 1.0f) * 0.5f * screenHeight else (1.0f - ndcY) * 0.5f * screenHeight
            if (!screenX.isFinite() || !screenY.isFinite() ||
                screenX < -maxMarginX || screenX > screenWidth + maxMarginX ||
                screenY < -maxMarginY || screenY > screenHeight + maxMarginY
            ) {
                return 0
            }

            outScreenX[i] = screenX
            outScreenY[i] = screenY
            outClipW[i] = clipW
            if (clipW < minW) minW = clipW
            if (clipW > maxW) maxW = clipW
        }

        outDepthBounds[0] = minW
        outDepthBounds[1] = maxW
        return segments
    }

    /**
     * Exact geodesic Spherical Linear Interpolation (SLERP) between two 3D unit vectors.
     * Guarantees constant angular velocity and unit-length output without vector shrinking across floor-to-wall flips.
     */
    fun slerpUnitNormal(
        cnx: Float,
        cny: Float,
        cnz: Float,
        tnx: Float,
        tny: Float,
        tnz: Float,
        t: Float,
        outNormal: FloatArray
    ) {
        if (outNormal.size < 3) return
        val clampedT = t.coerceIn(0f, 1f).toDouble()

        val cLen = sqrt((cnx * cnx + cny * cny + cnz * cnz).toDouble())
        val tLen = sqrt((tnx * tnx + tny * tny + tnz * tnz).toDouble())
        if (!cLen.isFinite() || cLen < 1e-6) {
            if (tLen.isFinite() && tLen >= 1e-6) {
                outNormal[0] = (tnx / tLen).toFloat()
                outNormal[1] = (tny / tLen).toFloat()
                outNormal[2] = (tnz / tLen).toFloat()
            } else {
                outNormal[0] = 0f; outNormal[1] = 1f; outNormal[2] = 0f
            }
            return
        }
        if (!tLen.isFinite() || tLen < 1e-6) {
            outNormal[0] = (cnx / cLen).toFloat()
            outNormal[1] = (cny / cLen).toFloat()
            outNormal[2] = (cnz / cLen).toFloat()
            return
        }

        val cx = cnx / cLen; val cy = cny / cLen; val cz = cnz / cLen
        var tx = tnx / tLen; var ty = tny / tLen; var tz = tnz / tLen

        var dot = (cx * tx + cy * ty + cz * tz).coerceIn(-1.0, 1.0)
        // Always travel the shortest spherical arc (align hemisphere)
        if (dot < 0.0) {
            tx = -tx; ty = -ty; tz = -tz
            dot = -dot
        }

        var rx: Double
        var ry: Double
        var rz: Double
        if (dot > 0.9995) {
            // Very small angle: normalized lerp avoids 0/sin(0) singularity with <1e-5 angular error
            rx = cx + (tx - cx) * clampedT
            ry = cy + (ty - cy) * clampedT
            rz = cz + (tz - cz) * clampedT
        } else {
            val theta = acos(dot)
            val sinTheta = sin(theta)
            val w0 = sin((1.0 - clampedT) * theta) / sinTheta
            val w1 = sin(clampedT * theta) / sinTheta
            rx = cx * w0 + tx * w1
            ry = cy * w0 + ty * w1
            rz = cz * w0 + tz * w1
        }

        val rLen = sqrt(rx * rx + ry * ry + rz * rz)
        if (rLen > 1e-6 && rLen.isFinite()) {
            outNormal[0] = (rx / rLen).toFloat()
            outNormal[1] = (ry / rLen).toFloat()
            outNormal[2] = (rz / rLen).toFloat()
        } else {
            outNormal[0] = tx.toFloat()
            outNormal[1] = ty.toFloat()
            outNormal[2] = tz.toFloat()
        }
    }

    /**
     * Softly attenuates tiny (< 5 deg) depth-triangulation wobble on horizontal floors/tables toward world +Y,
     * while preserving genuine > 5 deg inclined planes and walls completely unwarped.
     */
    fun stabilizeHorizontalNormal(
        nx: Double,
        ny: Double,
        nz: Double,
        outNormal: FloatArray
    ) {
        if (outNormal.size < 3) return
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (!len.isFinite() || len < 1e-6) {
            outNormal[0] = 0f; outNormal[1] = 1f; outNormal[2] = 0f
            return
        }
        val ux = nx / len
        val uy = ny / len
        val uz = nz / len
        val absY = abs(uy)
        // cos(5.0 deg) ~= 0.996195
        if (absY > 0.9962) {
            val signY = if (uy >= 0.0) 1.0 else -1.0
            val t = ((absY - 0.9962) / (1.0 - 0.9962)).coerceIn(0.0, 1.0)
            val bias = 0.65 * t * t * (3.0 - 2.0 * t)
            val bx = ux * (1.0 - bias)
            val by = uy * (1.0 - bias) + signY * bias
            val bz = uz * (1.0 - bias)
            val bLen = sqrt(bx * bx + by * by + bz * bz)
            if (bLen > 1e-6) {
                outNormal[0] = (bx / bLen).toFloat()
                outNormal[1] = (by / bLen).toFloat()
                outNormal[2] = (bz / bLen).toFloat()
                return
            }
        }
        outNormal[0] = ux.toFloat()
        outNormal[1] = uy.toFloat()
        outNormal[2] = uz.toFloat()
    }

    /**
     * Exact Euclidean distance in meters from the AR camera optical center to world point ([wx], [wy], [wz]),
     * computed directly in camera view space without heap allocations.
     */
    fun cameraDistanceToWorldPoint(
        wx: Double,
        wy: Double,
        wz: Double,
        viewMatrix: FloatArray
    ): Double {
        if (!isMatrixValid(viewMatrix)) return 1.0
        val fx = wx.toFloat()
        val fy = wy.toFloat()
        val fz = wz.toFloat()
        val vx = viewMatrix[0] * fx + viewMatrix[4] * fy + viewMatrix[8] * fz + viewMatrix[12]
        val vy = viewMatrix[1] * fx + viewMatrix[5] * fy + viewMatrix[9] * fz + viewMatrix[13]
        val vz = viewMatrix[2] * fx + viewMatrix[6] * fy + viewMatrix[10] * fz + viewMatrix[14]
        val dist = sqrt((vx * vx + vy * vy + vz * vz).toDouble())
        return if (dist.isFinite() && dist > 0.02) dist else 1.0
    }

    /**
     * Extracts exact camera world position `(camX, camY, camZ)` from an orthonormal ARCore/Vulkan [viewMatrix]
     * using `-R^T * t`, without matrix inversion allocations.
     */
    fun extractCameraWorldPosition(viewMatrix: FloatArray, outCamXYZ: DoubleArray): Boolean {
        if (outCamXYZ.size < 3 || !isMatrixValid(viewMatrix)) return false
        val tx = viewMatrix[12].toDouble()
        val ty = viewMatrix[13].toDouble()
        val tz = viewMatrix[14].toDouble()
        outCamXYZ[0] = -(viewMatrix[0] * tx + viewMatrix[1] * ty + viewMatrix[2] * tz)
        outCamXYZ[1] = -(viewMatrix[4] * tx + viewMatrix[5] * ty + viewMatrix[6] * tz)
        outCamXYZ[2] = -(viewMatrix[8] * tx + viewMatrix[9] * ty + viewMatrix[10] * tz)
        return true
    }

    /**
     * Projects a 3D horizontal circle (parallel to the ground/floor XZ plane, normal = (0, 1, 0))
     * centered at [center3D] with radius [radiusMeters] into a list of 2D screen points (forming an ellipse in perspective).
     */
    fun projectHorizontalGroundCircle(
        center3D: Point3D,
        radiusMeters: Double,
        viewMatrix: FloatArray,
        projectionMatrix: FloatArray,
        screenWidth: Int,
        screenHeight: Int,
        segments: Int = 32
    ): List<Pair<Float, Float>> {
        if (viewMatrix.size < 16 || projectionMatrix.size < 16 || screenWidth <= 0 || screenHeight <= 0) {
            return emptyList()
        }
        val result = ArrayList<Pair<Float, Float>>(segments)
        val step = 2.0 * Math.PI / segments
        for (i in 0 until segments) {
            val angle = i * step
            val x = center3D.x + radiusMeters * cos(angle)
            val y = center3D.y
            val z = center3D.z + radiusMeters * sin(angle)
            val pt = Point3D(x, y, z)
            val proj = projectWorldToScreen(pt, viewMatrix, projectionMatrix, screenWidth, screenHeight)
            if (proj != null) {
                result.add(proj)
            } else {
                return emptyList()
            }
        }
        return result
    }

    /**
     * Computes absolute cosine of incidence angle between a unit ray direction
     * and a surface normal vector, clamped to `[0f, 1f]`.
     */
    fun computeIncidenceCosine(
        rayDirX: Double,
        rayDirY: Double,
        rayDirZ: Double,
        normalX: Double,
        normalY: Double,
        normalZ: Double
    ): Float {
        val rLen = sqrt(rayDirX * rayDirX + rayDirY * rayDirY + rayDirZ * rayDirZ)
        val nLen = sqrt(normalX * normalX + normalY * normalY + normalZ * normalZ)
        if (!rLen.isFinite() || !nLen.isFinite() || rLen < 1e-6 || nLen < 1e-6) return 1.0f
        val dot = abs(
            (rayDirX / rLen) * (normalX / nLen) +
                (rayDirY / rLen) * (normalY / nLen) +
                (rayDirZ / rLen) * (normalZ / nLen)
        )
        return if (dot.isFinite()) dot.coerceIn(0.0, 1.0).toFloat() else 1.0f
    }

    /**
     * Computes exact closed-loop calibration factor `k = referenceMeters / rawMeasuredMeters`.
     * Returns `Double.NaN` if either input is non-finite or below 5 mm physical minimum.
     */
    fun computeCalibratedScaleFactor(referenceMeters: Double, rawMeasuredMeters: Double): Double {
        if (!referenceMeters.isFinite() || !rawMeasuredMeters.isFinite()) return Double.NaN
        if (referenceMeters <= 0.005 || rawMeasuredMeters <= 0.005) return Double.NaN
        return referenceMeters / rawMeasuredMeters
    }

    /**
     * Zero-allocation confidence-weighted RANSAC + Total Least Squares (3x3 Jacobi eigensolver)
     * local tangent plane fitting over unprojected 3D Raw Depth ROI points, followed by exact
     * center optical ray intersection and range consistency gating.
     *
     * Writes `[nx, ny, nz, px, py, pz, inlierWeightRatio]` into [outPlane7]
     * and `[hitX, hitY, hitZ, rayT]` into [outHitXYZT].
     */
    fun fitConfidenceWeightedLocalPlane(
        xs: DoubleArray,
        ys: DoubleArray,
        zs: DoubleArray,
        weights: DoubleArray,
        count: Int,
        rayOriginX: Double,
        rayOriginY: Double,
        rayOriginZ: Double,
        rayDirX: Double,
        rayDirY: Double,
        rayDirZ: Double,
        inlierDistThreshold: Double = 0.025,
        minCosIncidence: Double = 0.22,
        minT: Double = 0.10,
        maxT: Double = 8.0,
        outPlane7: DoubleArray,
        outHitXYZT: DoubleArray
    ): Boolean {
        if (count < 4 ||
            count > xs.size || count > ys.size || count > zs.size || count > weights.size ||
            outPlane7.size < 7 || outHitXYZT.size < 4
        ) {
            return false
        }
        val rLen = sqrt(rayDirX * rayDirX + rayDirY * rayDirY + rayDirZ * rayDirZ)
        if (!rLen.isFinite() || rLen < 1e-6) return false
        val rdx = rayDirX / rLen
        val rdy = rayDirY / rLen
        val rdz = rayDirZ / rLen

        var totalWeight = 0.0
        for (i in 0 until count) {
            val w = weights[i]
            if (!xs[i].isFinite() || !ys[i].isFinite() || !zs[i].isFinite() || !w.isFinite() || w < 0.0) {
                return false
            }
            totalWeight += w
        }
        if (totalWeight <= 1e-6) return false

        val thresh = inlierDistThreshold.coerceIn(0.005, 0.25)
        val invThreshSq = 1.0 / (thresh * thresh)
        val stepI = (count / 6).coerceAtLeast(1)
        val stepJ = (count / 7).coerceAtLeast(1)
        val rawStepK = (count / 8).coerceAtLeast(1)
        val stepK = if (count > 12 && rawStepK == stepJ) (rawStepK - 1).coerceAtLeast(1) else rawStepK

        var bestScore = -1.0
        var bestInliers = 0
        var bestInlierW = 0.0
        var bestNx = 0.0
        var bestNy = 0.0
        var bestNz = 0.0
        var bestPx = 0.0
        var bestPy = 0.0
        var bestPz = 0.0

        var i = 0
        while (i < count - 2) {
            val x1 = xs[i]; val y1 = ys[i]; val z1 = zs[i]
            var j = i + 1
            while (j < count - 1) {
                val ax = xs[j] - x1
                val ay = ys[j] - y1
                val az = zs[j] - z1
                if (ax * ax + ay * ay + az * az >= 0.000016) {
                    var k = j + 1
                    while (k < count) {
                        val bx = xs[k] - x1
                        val by = ys[k] - y1
                        val bz = zs[k] - z1
                        val cnx = ay * bz - az * by
                        val cny = az * bx - ax * bz
                        val cnz = ax * by - ay * bx
                        val cnLen = sqrt(cnx * cnx + cny * cny + cnz * cnz)
                        if (cnLen > 1e-5) {
                            val ux = cnx / cnLen
                            val uy = cny / cnLen
                            val uz = cnz / cnLen
                            val cosInc = abs(ux * rdx + uy * rdy + uz * rdz)
                            if (cosInc >= minCosIncidence * 0.70) {
                                var score = 0.0
                                var inliers = 0
                                var inlierW = 0.0
                                for (m in 0 until count) {
                                    val w = weights[m]
                                    if (w <= 0.0) continue
                                    val dist = abs((xs[m] - x1) * ux + (ys[m] - y1) * uy + (zs[m] - z1) * uz)
                                    if (dist <= thresh) {
                                        inliers++
                                        inlierW += w
                                        score += w * (1.0 - (dist * dist * invThreshSq))
                                    }
                                }
                                if (inliers >= 4 && score > bestScore) {
                                    bestScore = score
                                    bestInliers = inliers
                                    bestInlierW = inlierW
                                    bestNx = ux; bestNy = uy; bestNz = uz
                                    bestPx = x1; bestPy = y1; bestPz = z1
                                }
                            }
                        }
                        k += stepK
                    }
                }
                j += stepJ
            }
            i += stepI
        }

        if (bestInliers < 4 || (bestInlierW / totalWeight) < 0.45) {
            return false
        }

        // Compute weighted centroid over RANSAC inliers
        var sumW = 0.0
        var cx = 0.0
        var cy = 0.0
        var cz = 0.0
        for (m in 0 until count) {
            val w = weights[m]
            if (w <= 0.0) continue
            val dist = abs((xs[m] - bestPx) * bestNx + (ys[m] - bestPy) * bestNy + (zs[m] - bestPz) * bestNz)
            if (dist <= thresh) {
                sumW += w
                cx += w * xs[m]
                cy += w * ys[m]
                cz += w * zs[m]
            }
        }
        if (sumW <= 1e-6) return false
        cx /= sumW
        cy /= sumW
        cz /= sumW

        // Weighted 3x3 covariance matrix for Total Least Squares (scalar Jacobi eigensolver)
        var a00 = 0.0; var a01 = 0.0; var a02 = 0.0
        var a11 = 0.0; var a12 = 0.0; var a22 = 0.0
        for (m in 0 until count) {
            val w = weights[m]
            if (w <= 0.0) continue
            val dist = abs((xs[m] - bestPx) * bestNx + (ys[m] - bestPy) * bestNy + (zs[m] - bestPz) * bestNz)
            if (dist <= thresh) {
                val dx = xs[m] - cx
                val dy = ys[m] - cy
                val dz = zs[m] - cz
                a00 += w * dx * dx
                a01 += w * dx * dy
                a02 += w * dx * dz
                a11 += w * dy * dy
                a12 += w * dy * dz
                a22 += w * dz * dz
            }
        }

        var v00 = 1.0; var v01 = 0.0; var v02 = 0.0
        var v10 = 0.0; var v11 = 1.0; var v12 = 0.0
        var v20 = 0.0; var v21 = 0.0; var v22 = 1.0

        for (sweep in 0 until 12) {
            val abs01 = abs(a01); val abs02 = abs(a02); val abs12 = abs(a12)
            if (abs01 <= 1e-12 && abs02 <= 1e-12 && abs12 <= 1e-12) break

            if (abs01 > 1e-12) {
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
            if (abs(a02) > 1e-12) {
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
            if (abs(a12) > 1e-12) {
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

        // Eigenvector with smallest eigenvalue = TLS surface normal
        var fnx: Double
        var fny: Double
        var fnz: Double
        if (a00 <= a11 && a00 <= a22) {
            fnx = v00; fny = v10; fnz = v20
        } else if (a11 <= a00 && a11 <= a22) {
            fnx = v01; fny = v11; fnz = v21
        } else {
            fnx = v02; fny = v12; fnz = v22
        }

        val fLen = sqrt(fnx * fnx + fny * fny + fnz * fnz)
        if (!fLen.isFinite() || fLen < 1e-6) {
            fnx = bestNx; fny = bestNy; fnz = bestNz
        } else {
            fnx /= fLen; fny /= fLen; fnz /= fLen
            if (abs(fnx * bestNx + fny * bestNy + fnz * bestNz) < 0.90) {
                fnx = bestNx; fny = bestNy; fnz = bestNz
            }
        }

        // Orient normal toward camera
        if (fnx * (-rdx) + fny * (-rdy) + fnz * (-rdz) < 0.0) {
            fnx = -fnx; fny = -fny; fnz = -fnz
        }

        // Compute weighted mean inlier range & verify inlier ratio against refined plane
        var finalInlierW = 0.0
        var meanRange = 0.0
        for (m in 0 until count) {
            val w = weights[m]
            if (w <= 0.0) continue
            val dist = abs((xs[m] - cx) * fnx + (ys[m] - cy) * fny + (zs[m] - cz) * fnz)
            if (dist <= thresh) {
                val rDx = xs[m] - rayOriginX
                val rDy = ys[m] - rayOriginY
                val rDz = zs[m] - rayOriginZ
                val rng = sqrt(rDx * rDx + rDy * rDy + rDz * rDz)
                finalInlierW += w
                meanRange += w * rng
            }
        }
        val inlierRatio = finalInlierW / totalWeight
        if (inlierRatio < 0.45 || finalInlierW <= 1e-6) return false
        meanRange /= finalInlierW

        // Intersect center optical ray with refined local tangent plane
        if (!rayPlaneIntersection(
                rayOriginX = rayOriginX,
                rayOriginY = rayOriginY,
                rayOriginZ = rayOriginZ,
                rayDirX = rdx,
                rayDirY = rdy,
                rayDirZ = rdz,
                planePointX = cx,
                planePointY = cy,
                planePointZ = cz,
                planeNormalX = fnx,
                planeNormalY = fny,
                planeNormalZ = fnz,
                minCosIncidence = minCosIncidence,
                minT = minT,
                maxT = maxT,
                outHitXYZT = outHitXYZT
            )
        ) {
            return false
        }

        // Reject wild oblique extrapolations whose range diverges from the inlier patch
        if (abs(outHitXYZT[3] - meanRange) > 0.15 * meanRange + 0.08) {
            return false
        }

        outPlane7[0] = fnx
        outPlane7[1] = fny
        outPlane7[2] = fnz
        outPlane7[3] = cx
        outPlane7[4] = cy
        outPlane7[5] = cz
        outPlane7[6] = inlierRatio.coerceIn(0.0, 1.0)
        return true
    }

    /**
     * Zero-allocation Y-plane 3x3 Sobel ROI edge finder with sub-pixel parabolic refinement.
     * Searches a ±[searchRadiusPx] image-pixel neighborhood around ([centerX], [centerY]).
     * Returns 0f (and writes [centerX], [centerY]) when gradient magnitude is below
     * [minGradientThreshold], ensuring blank white walls never produce false edge snaps.
     */
    fun findStrongestLocalEdgeXY(
        luma: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        centerX: Float,
        centerY: Float,
        searchRadiusPx: Int = 14,
        minGradientThreshold: Float = 42f,
        outBestXY: FloatArray
    ): Float {
        if (outBestXY.size < 2 || !centerX.isFinite() || !centerY.isFinite()) return 0f
        if (width < 8 || height < 8 || pixelStride < 1 || rowStride < width) {
            outBestXY[0] = centerX
            outBestXY[1] = centerY
            return 0f
        }
        val limit = luma.limit()
        val maxRequiredOffset = (height - 1) * rowStride + (width - 1) * pixelStride
        if (maxRequiredOffset >= limit) {
            outBestXY[0] = centerX
            outBestXY[1] = centerY
            return 0f
        }

        val cx = centerX.roundToInt().coerceIn(1, width - 2)
        val cy = centerY.roundToInt().coerceIn(1, height - 2)
        val r = searchRadiusPx.coerceIn(2, 32)
        val x0 = (cx - r).coerceAtLeast(1)
        val x1 = (cx + r).coerceAtMost(width - 2)
        val y0 = (cy - r).coerceAtLeast(1)
        val y1 = (cy + r).coerceAtMost(height - 2)
        if (x0 > x1 || y0 > y1) {
            outBestXY[0] = centerX
            outBestXY[1] = centerY
            return 0f
        }

        fun sobelMagAt(px: Int, py: Int): Float {
            val rPrev = (py - 1) * rowStride
            val rCurr = py * rowStride
            val rNext = (py + 1) * rowStride
            val cPrev = (px - 1) * pixelStride
            val cCurr = px * pixelStride
            val cNext = (px + 1) * pixelStride

            val p00 = luma.get(rPrev + cPrev).toInt() and 0xFF
            val p10 = luma.get(rPrev + cCurr).toInt() and 0xFF
            val p20 = luma.get(rPrev + cNext).toInt() and 0xFF
            val p01 = luma.get(rCurr + cPrev).toInt() and 0xFF
            val p21 = luma.get(rCurr + cNext).toInt() and 0xFF
            val p02 = luma.get(rNext + cPrev).toInt() and 0xFF
            val p12 = luma.get(rNext + cCurr).toInt() and 0xFF
            val p22 = luma.get(rNext + cNext).toInt() and 0xFF

            val gx = (-p00 + p20) + ((-p01 + p21) shl 1) + (-p02 + p22)
            val gy = (-p00 - (p10 shl 1) - p20) + (p02 + (p12 shl 1) + p22)
            return sqrt((gx * gx + gy * gy).toFloat()) * 0.25f
        }

        val maxR2 = (r * r).toFloat().coerceAtLeast(1f)
        var bestScore = -1f
        var bestMag = 0f
        var bestPx = cx
        var bestPy = cy

        for (py in y0..y1) {
            val dy = py - cy
            val dy2 = (dy * dy).toFloat()
            for (px in x0..x1) {
                val dx = px - cx
                val mag = sobelMagAt(px, py)
                val distPenalty = 1f - 0.12f * ((dx * dx).toFloat() + dy2) / maxR2
                val score = mag * distPenalty
                if (score > bestScore) {
                    bestScore = score
                    bestMag = mag
                    bestPx = px
                    bestPy = py
                }
            }
        }

        if (bestMag < minGradientThreshold) {
            outBestXY[0] = centerX
            outBestXY[1] = centerY
            return 0f
        }

        var offX = 0f
        if (bestPx in 2..(width - 3)) {
            val gL = sobelMagAt(bestPx - 1, bestPy)
            val gC = bestMag
            val gR = sobelMagAt(bestPx + 1, bestPy)
            val denom = gL - 2f * gC + gR
            if (denom < -1e-3f) {
                offX = (0.5f * (gL - gR) / denom).coerceIn(-0.5f, 0.5f)
            }
        }
        var offY = 0f
        if (bestPy in 2..(height - 3)) {
            val gU = sobelMagAt(bestPx, bestPy - 1)
            val gC = bestMag
            val gD = sobelMagAt(bestPx, bestPy + 1)
            val denom = gU - 2f * gC + gD
            if (denom < -1e-3f) {
                offY = (0.5f * (gU - gD) / denom).coerceIn(-0.5f, 0.5f)
            }
        }

        outBestXY[0] = (bestPx + offX).coerceIn(1f, (width - 2).toFloat())
        outBestXY[1] = (bestPy + offY).coerceIn(1f, (height - 2).toFloat())
        return bestMag
    }

    /**
     * Extracts normalized camera optical forward ray `[camX, camY, camZ, fwdX, fwdY, fwdZ]` in world coordinates
     * from an orthonormal 4x4 column-major ARCore/Vulkan [viewMatrix].
     */
    fun extractCameraOriginAndForwardRay(viewMatrix: FloatArray, outRay6: DoubleArray): Boolean {
        if (outRay6.size < 6 || !isMatrixValid(viewMatrix)) return false
        val tx = viewMatrix[12].toDouble()
        val ty = viewMatrix[13].toDouble()
        val tz = viewMatrix[14].toDouble()
        outRay6[0] = -(viewMatrix[0] * tx + viewMatrix[1] * ty + viewMatrix[2] * tz)
        outRay6[1] = -(viewMatrix[4] * tx + viewMatrix[5] * ty + viewMatrix[6] * tz)
        outRay6[2] = -(viewMatrix[8] * tx + viewMatrix[9] * ty + viewMatrix[10] * tz)

        val fx = -viewMatrix[2].toDouble()
        val fy = -viewMatrix[6].toDouble()
        val fz = -viewMatrix[10].toDouble()
        val fLen = sqrt(fx * fx + fy * fy + fz * fz)
        if (!fLen.isFinite() || fLen < 1e-6) return false
        outRay6[3] = fx / fLen
        outRay6[4] = fy / fLen
        outRay6[5] = fz / fLen
        return true
    }

    /**
     * Evaluates proximity of the camera optical ray (and optional surface hit point) to the infinite
     * vertical ground plumb line passing through `(anchorX, *, anchorZ)`.
     *
     * Writes `[snappedX, snappedY, snappedZ, minHorizDistMeters, rayT]` into [outResult5] (size >= 5).
     * Returns `true` when snapping should engage or remain active (with hysteresis).
     */
    fun evaluateVerticalPlumbSnap(
        rayOriginX: Double,
        rayOriginY: Double,
        rayOriginZ: Double,
        rayDirX: Double,
        rayDirY: Double,
        rayDirZ: Double,
        anchorX: Double,
        anchorY: Double,
        anchorZ: Double,
        isCurrentlySnapped: Boolean,
        outResult5: DoubleArray,
        surfacePointX: Double = Double.NaN,
        surfacePointY: Double = Double.NaN,
        surfacePointZ: Double = Double.NaN
    ): Boolean {
        if (outResult5.size < 5) return false
        if (!rayOriginX.isFinite() || !rayOriginY.isFinite() || !rayOriginZ.isFinite()) return false
        val rLen = sqrt(rayDirX * rayDirX + rayDirY * rayDirY + rayDirZ * rayDirZ)
        if (!rLen.isFinite() || rLen < 1e-6) return false
        val rdx = rayDirX / rLen
        val rdy = rayDirY / rLen
        val rdz = rayDirZ / rLen

        val dXzSq = rdx * rdx + rdz * rdz
        val relX = anchorX - rayOriginX
        val relZ = anchorZ - rayOriginZ
        val camDistXz = sqrt(relX * relX + relZ * relZ)

        val rayT: Double
        val targetY: Double
        val perpDist: Double
        if (dXzSq > 1e-6) {
            rayT = (relX * rdx + relZ * rdz) / dXzSq
            if (!rayT.isFinite() || rayT < 0.15 || rayT > 20.0) return false
            val closestX = rayOriginX + rayT * rdx
            val closestZ = rayOriginZ + rayT * rdz
            targetY = rayOriginY + rayT * rdy
            val dx = closestX - anchorX
            val dz = closestZ - anchorZ
            perpDist = sqrt(dx * dx + dz * dz)
        } else {
            if (camDistXz > 0.30) return false
            rayT = abs(anchorY - rayOriginY).coerceIn(0.25, 10.0)
            targetY = if (rdy >= 0.0) anchorY + 0.5 else anchorY - 0.5
            perpDist = camDistXz
        }

        val baseEnterRadius = (max(camDistXz, rayT) * 0.075).coerceIn(0.06, 0.24)
        val effectiveRadius = if (isCurrentlySnapped) baseEnterRadius * 1.45 else baseEnterRadius

        val surfaceXzDist = if (surfacePointX.isFinite() && surfacePointZ.isFinite()) {
            val sx = surfacePointX - anchorX
            val sz = surfacePointZ - anchorZ
            sqrt(sx * sx + sz * sz)
        } else Double.POSITIVE_INFINITY

        if (perpDist > effectiveRadius && surfaceXzDist > effectiveRadius) {
            return false
        }

        val resolvedY = if (surfaceXzDist <= effectiveRadius && surfacePointY.isFinite()) {
            surfacePointY
        } else {
            targetY
        }

        if (!resolvedY.isFinite()) return false
        // Avoid locking prematurely while resting on the same floor spot right at anchor P1
        if (abs(resolvedY - anchorY) < 0.03 && surfacePointX.isFinite()) {
            return false
        }

        outResult5[0] = anchorX
        outResult5[1] = resolvedY
        outResult5[2] = anchorZ
        outResult5[3] = min(perpDist, surfaceXzDist)
        outResult5[4] = rayT
        return true
    }
}
