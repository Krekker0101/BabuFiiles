package com.example.engine.scanner

import com.example.domain.model.NormPoint
import com.example.domain.model.NormalizedQuad
import com.example.domain.model.ScannerPageSize
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class DetectionResult(
    val quad: NormalizedQuad?,
    val sharpnessScore: Float,
    val detectedSize: ScannerPageSize,
    val isSharp: Boolean
)

/**
 * Pure Kotlin real-time offline document boundary & sharpness detector.
 * Processes Y-plane luminance downscaled to <= 480 px (fast < 30ms on 2GB RAM phones)
 * using 3x3 blur -> Sobel/Canny-style hysteresis -> border hull -> Douglas-Peucker approxPolyDP.
 */
object DocumentDetector {

    fun analyzeLuminanceFrame(
        yBytes: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        rotationDegrees: Int
    ): DetectionResult {
        if (width < 32 || height < 32) {
            return DetectionResult(null, 0f, ScannerPageSize.A4, false)
        }

        // Downsample to ~240x320 working grid for blazing fast real-time detection
        val step = max(1, max(width, height) / 240)
        val rawW = width / step
        val rawH = height / step
        val rawGray = IntArray(rawW * rawH)
        for (ry in 0 until rawH) {
            val srcRow = ry * step * rowStride
            for (rx in 0 until rawW) {
                val idx = srcRow + rx * step
                rawGray[ry * rawW + rx] = if (idx < yBytes.size) (yBytes[idx].toInt() and 0xFF) else 0
            }
        }

        // Rotate grid to upright display coordinates if needed
        val (w, h, gray) = rotateGrid(rawGray, rawW, rawH, rotationDegrees)
        if (w < 24 || h < 24) return DetectionResult(null, 0f, ScannerPageSize.A4, false)

        // 1. 3x3 Gaussian-like blur
        val blurred = IntArray(w * h)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val sum =
                    gray[(y - 1) * w + (x - 1)] + 2 * gray[(y - 1) * w + x] + gray[(y - 1) * w + (x + 1)] +
                    2 * gray[row + (x - 1)] + 4 * gray[row + x] + 2 * gray[row + (x + 1)] +
                    gray[(y + 1) * w + (x - 1)] + 2 * gray[(y + 1) * w + x] + gray[(y + 1) * w + (x + 1)]
                blurred[row + x] = sum shr 4
            }
        }

        // 2. Laplacian variance for sharpness + Sobel gradient magnitude
        var lapSum = 0.0
        var lapSqSum = 0.0
        var lapCount = 0
        val grad = IntArray(w * h)
        var gradSum = 0L

        for (y in 2 until h - 2) {
            val row = y * w
            for (x in 2 until w - 2) {
                val c = blurred[row + x]
                val lap = abs(
                    blurred[(y - 1) * w + x] + blurred[(y + 1) * w + x] +
                    blurred[row + x - 1] + blurred[row + x + 1] - 4 * c
                )
                lapSum += lap
                lapSqSum += lap * lap
                lapCount++

                val gx = -blurred[(y - 1) * w + x - 1] + blurred[(y - 1) * w + x + 1] -
                    2 * blurred[row + x - 1] + 2 * blurred[row + x + 1] -
                    blurred[(y + 1) * w + x - 1] + blurred[(y + 1) * w + x + 1]
                val gy = -blurred[(y - 1) * w + x - 1] - 2 * blurred[(y - 1) * w + x] - blurred[(y - 1) * w + x + 1] +
                    blurred[(y + 1) * w + x - 1] + 2 * blurred[(y + 1) * w + x] + blurred[(y + 1) * w + x + 1]
                val mag = abs(gx) + abs(gy)
                grad[row + x] = mag
                gradSum += mag
            }
        }

        val meanLap = if (lapCount > 0) lapSum / lapCount else 0.0
        val lapVar = if (lapCount > 0) (lapSqSum / lapCount - meanLap * meanLap).toFloat() else 0f
        val isSharp = lapVar > 45f

        val avgGrad = (gradSum / max(1, (w - 4) * (h - 4))).toInt()
        val highThresh = max(70, avgGrad * 2)

        // 3. Collect strong edge points & find extreme corners (TL, TR, BR, BL) via diamond-score projection
        // Using outer boundary points after filtering noisy center clutter
        val edgePoints = ArrayList<NormPoint>(512)
        val marginX = (w * 0.04f).toInt()
        val marginY = (h * 0.04f).toInt()
        for (y in marginY until (h - marginY)) {
            val row = y * w
            for (x in marginX until (w - marginX)) {
                if (grad[row + x] >= highThresh) {
                    edgePoints.add(NormPoint(x.toFloat(), y.toFloat()))
                }
            }
        }

        if (edgePoints.size < 40) {
            return DetectionResult(null, lapVar, ScannerPageSize.A4, isSharp)
        }

        // Compute convex hull of strong edge points, then Douglas-Peucker approxPolyDP to 4 vertices
        val hull = convexHull(edgePoints)
        val quadPts = simplifyToQuad(hull, w.toFloat(), h.toFloat())
            ?: return DetectionResult(null, lapVar, ScannerPageSize.A4, isSharp)

        val ordered = orderQuadClockwise(quadPts)
        val area = polygonArea(ordered)
        val frameArea = (w * h).toFloat()
        if (area < frameArea * 0.14f || area > frameArea * 0.96f) {
            return DetectionResult(null, lapVar, ScannerPageSize.A4, isSharp)
        }

        val normQuad = NormalizedQuad(
            topLeft = NormPoint((ordered[0].x / w).coerceIn(0.02f, 0.98f), (ordered[0].y / h).coerceIn(0.02f, 0.98f)),
            topRight = NormPoint((ordered[1].x / w).coerceIn(0.02f, 0.98f), (ordered[1].y / h).coerceIn(0.02f, 0.98f)),
            bottomRight = NormPoint((ordered[2].x / w).coerceIn(0.02f, 0.98f), (ordered[2].y / h).coerceIn(0.02f, 0.98f)),
            bottomLeft = NormPoint((ordered[3].x / w).coerceIn(0.02f, 0.98f), (ordered[3].y / h).coerceIn(0.02f, 0.98f))
        )

        val detectedSize = classifyPageSize(ordered)
        return DetectionResult(normQuad, lapVar, detectedSize, isSharp)
    }

    fun classifyPageSize(quadPixels: List<NormPoint>): ScannerPageSize {
        if (quadPixels.size != 4) return ScannerPageSize.A4
        val topW = hypot((quadPixels[1].x - quadPixels[0].x).toDouble(), (quadPixels[1].y - quadPixels[0].y).toDouble())
        val botW = hypot((quadPixels[2].x - quadPixels[3].x).toDouble(), (quadPixels[2].y - quadPixels[3].y).toDouble())
        val leftH = hypot((quadPixels[3].x - quadPixels[0].x).toDouble(), (quadPixels[3].y - quadPixels[0].y).toDouble())
        val rightH = hypot((quadPixels[2].x - quadPixels[1].x).toDouble(), (quadPixels[2].y - quadPixels[1].y).toDouble())
        val avgW = ((topW + botW) / 2.0).toFloat().coerceAtLeast(1f)
        val avgH = ((leftH + rightH) / 2.0).toFloat().coerceAtLeast(1f)
        val shortOverLong = min(avgW, avgH) / max(avgW, avgH)

        return when {
            shortOverLong < 0.48f -> ScannerPageSize.RECEIPT
            abs(shortOverLong - 0.630f) < 0.045f -> ScannerPageSize.ID_CARD
            abs(shortOverLong - 0.707f) < 0.045f -> ScannerPageSize.A4
            abs(shortOverLong - 0.773f) < 0.045f -> ScannerPageSize.LETTER
            else -> ScannerPageSize.AUTO
        }
    }

    fun isQuadStable(a: NormalizedQuad, b: NormalizedQuad, maxDelta: Float = 0.028f): Boolean {
        val ptsA = a.asList()
        val ptsB = b.asList()
        for (i in 0..3) {
            val d = hypot((ptsA[i].x - ptsB[i].x).toDouble(), (ptsA[i].y - ptsB[i].y).toDouble()).toFloat()
            if (d > maxDelta) return false
        }
        return true
    }

    private fun rotateGrid(src: IntArray, w: Int, h: Int, degrees: Int): Triple<Int, Int, IntArray> {
        val norm = ((degrees % 360) + 360) % 360
        if (norm == 0) return Triple(w, h, src)
        return when (norm) {
            90 -> {
                val dst = IntArray(w * h)
                for (y in 0 until h) for (x in 0 until w) {
                    dst[x * h + (h - 1 - y)] = src[y * w + x]
                }
                Triple(h, w, dst)
            }
            180 -> {
                val dst = IntArray(w * h)
                for (i in src.indices) dst[src.size - 1 - i] = src[i]
                Triple(w, h, dst)
            }
            270 -> {
                val dst = IntArray(w * h)
                for (y in 0 until h) for (x in 0 until w) {
                    dst[(w - 1 - x) * h + y] = src[y * w + x]
                }
                Triple(h, w, dst)
            }
            else -> Triple(w, h, src)
        }
    }

    private fun convexHull(points: List<NormPoint>): List<NormPoint> {
        if (points.size <= 3) return points
        val sorted = points.sortedWith(compareBy<NormPoint> { it.x }.thenBy { it.y })
        val lower = ArrayList<NormPoint>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0f) {
                lower.removeAt(lower.lastIndex)
            }
            lower.add(p)
        }
        val upper = ArrayList<NormPoint>()
        for (i in sorted.indices.reversed()) {
            val p = sorted[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0f) {
                upper.removeAt(upper.lastIndex)
            }
            upper.add(p)
        }
        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        lower.addAll(upper)
        return lower
    }

    private fun cross(o: NormPoint, a: NormPoint, b: NormPoint): Float =
        (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    /**
     * Ramer-Douglas-Peucker simplification of closed hull down to 4 dominant corners.
     */
    private fun simplifyToQuad(hull: List<NormPoint>, w: Float, h: Float): List<NormPoint>? {
        if (hull.size < 4) return null
        val diag = sqrt(w * w + h * h)
        var eps = diag * 0.02f
        var simplified = rdpClosed(hull, eps)
        var guard = 0
        while (simplified.size > 4 && guard < 12) {
            eps *= 1.35f
            simplified = rdpClosed(hull, eps)
            guard++
        }
        if (simplified.size == 4) return simplified

        // Fallback: extreme 4 corners from hull
        val tl = hull.minByOrNull { it.x + it.y } ?: return null
        val br = hull.maxByOrNull { it.x + it.y } ?: return null
        val tr = hull.maxByOrNull { it.x - it.y } ?: return null
        val bl = hull.minByOrNull { it.x - it.y } ?: return null
        val distinct = listOf(tl, tr, br, bl)
        if (distinct.toSet().size < 4) return null
        return distinct
    }

    private fun rdpClosed(pts: List<NormPoint>, epsilon: Float): List<NormPoint> {
        if (pts.size <= 4) return pts
        val closed = pts + pts.first()
        val reduced = rdp(closed, epsilon)
        return if (reduced.size > 1) reduced.dropLast(1) else reduced
    }

    private fun rdp(pts: List<NormPoint>, epsilon: Float): List<NormPoint> {
        if (pts.size < 3) return pts
        val start = pts.first()
        val end = pts.last()
        var maxDist = 0f
        var idx = 0
        for (i in 1 until pts.lastIndex) {
            val d = pointToSegmentDistance(pts[i], start, end)
            if (d > maxDist) {
                maxDist = d
                idx = i
            }
        }
        return if (maxDist > epsilon) {
            val left = rdp(pts.subList(0, idx + 1), epsilon)
            val right = rdp(pts.subList(idx, pts.size), epsilon)
            left.dropLast(1) + right
        } else {
            listOf(start, end)
        }
    }

    private fun pointToSegmentDistance(p: NormPoint, a: NormPoint, b: NormPoint): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lenSq = dx * dx + dy * dy
        if (lenSq == 0f) return hypot((p.x - a.x).toDouble(), (p.y - a.y).toDouble()).toFloat()
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
        val projX = a.x + t * dx
        val projY = a.y + t * dy
        return hypot((p.x - projX).toDouble(), (p.y - projY).toDouble()).toFloat()
    }

    private fun orderQuadClockwise(pts: List<NormPoint>): List<NormPoint> {
        val tl = pts.minBy { it.x + it.y }
        val br = pts.maxBy { it.x + it.y }
        val tr = pts.maxBy { it.x - it.y }
        val bl = pts.minBy { it.x - it.y }
        return listOf(tl, tr, br, bl)
    }

    private fun polygonArea(pts: List<NormPoint>): Float {
        var sum = 0f
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            sum += (a.x * b.y - b.x * a.y)
        }
        return abs(sum) * 0.5f
    }
}
