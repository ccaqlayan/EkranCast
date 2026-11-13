package com.example.data

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code Finder, Perspective Sampler, Reed-Solomon Error Corrector,
 * and Bitstream Decoder for CameraX YUV_420_888 luminance frames and synthetic bit matrices.
 * Supports QR Versions 1..10 (21x21 up to 57x57), Error Correction Levels L/M/Q/H, all 8 masks,
 * Numeric, Alphanumeric, and UTF-8 Byte modes, and both dark-on-light and light-on-dark codes.
 */
object QrCodeFrameDecoder {

  fun decodeLuminanceFrame(
    yBuffer: ByteBuffer,
    width: Int,
    height: Int,
    rowStride: Int,
  ): String? {
    if (width < 48 || height < 48) return null
    // Downsample very large camera frames (~2x) for fast real-time analysis (<15ms per frame)
    val step = if (min(width, height) > 720) 2 else 1
    val w = width / step
    val h = height / step
    val luma = IntArray(w * h)
    yBuffer.rewind()
    val limit = yBuffer.remaining()

    for (y in 0 until h) {
      val srcRowOffset = (y * step) * rowStride
      val dstRowOffset = y * w
      for (x in 0 until w) {
        val idx = srcRowOffset + (x * step)
        luma[dstRowOffset + x] = if (idx in 0 until limit) {
          yBuffer.get(idx).toInt() and 0xFF
        } else {
          128
        }
      }
    }

    val binary = binarizeAdaptiveBlock(luma, w, h)
    decodeFromBinaryImage(binary, w, h)?.let { return it }

    // Also try inverted polarity in case the smartboard displays a light-on-dark QR code
    val inverted = BooleanArray(binary.size) { !binary[it] }
    return decodeFromBinaryImage(inverted, w, h)
  }

  private fun binarizeAdaptiveBlock(luma: IntArray, width: Int, height: Int): BooleanArray {
    val blockSize = 16
    val gridW = (width + blockSize - 1) / blockSize
    val gridH = (height + blockSize - 1) / blockSize
    val thresholds = IntArray(gridW * gridH)

    for (gy in 0 until gridH) {
      val y0 = gy * blockSize
      val y1 = min(height, y0 + blockSize)
      for (gx in 0 until gridW) {
        val x0 = gx * blockSize
        val x1 = min(width, x0 + blockSize)
        var sum = 0
        var minV = 255
        var maxV = 0
        var count = 0
        for (y in y0 until y1) {
          val rowOff = y * width
          for (x in x0 until x1) {
            val v = luma[rowOff + x]
            sum += v
            if (v < minV) minV = v
            if (v > maxV) maxV = v
            count++
          }
        }
        val avg = if (count > 0) sum / count else 128
        thresholds[gy * gridW + gx] = if (maxV - minV <= 18) minV / 2 else avg
      }
    }

    val out = BooleanArray(width * height)
    for (gy in 0 until gridH) {
      val y0 = gy * blockSize
      val y1 = min(height, y0 + blockSize)
      for (gx in 0 until gridW) {
        // Average 3x3 neighboring block thresholds to avoid block boundary artifacts
        var tSum = 0
        var tCount = 0
        for (dy in -1..1) {
          val ny = (gy + dy).coerceIn(0, gridH - 1)
          for (dx in -1..1) {
            val nx = (gx + dx).coerceIn(0, gridW - 1)
            tSum += thresholds[ny * gridW + nx]
            tCount++
          }
        }
        val threshold = (tSum / tCount) - 3
        val x0 = gx * blockSize
        val x1 = min(width, x0 + blockSize)
        for (y in y0 until y1) {
          val rowOff = y * width
          for (x in x0 until x1) {
            out[rowOff + x] = luma[rowOff + x] <= threshold
          }
        }
      }
    }
    return out
  }

  private data class FinderCenter(
    val x: Float,
    val y: Float,
    val moduleSize: Float,
    val count: Int = 1,
  )

  fun decodeFromBinaryImage(image: BooleanArray, width: Int, height: Int): String? {
    val centers = findFinderPatterns(image, width, height)
    if (centers.size < 3) return null

    val topCandidates = centers.sortedByDescending { it.count * 10f + it.moduleSize }.take(6)
    val n = topCandidates.size
    for (i in 0 until n - 2) {
      for (j in i + 1 until n - 1) {
        for (k in j + 1 until n) {
          val ordered = orderFinderTriple(topCandidates[i], topCandidates[j], topCandidates[k])
            ?: continue
          val (tl, tr, bl) = ordered
          extractAndDecodeFromFinders(image, width, height, tl, tr, bl)?.let { return it }
        }
      }
    }
    return null
  }

  private fun findFinderPatterns(
    image: BooleanArray,
    width: Int,
    height: Int,
  ): List<FinderCenter> {
    val clusters = ArrayList<FinderCenter>()
    val rowSkip = max(1, height / 180)
    val counts = IntArray(5)

    for (y in 0 until height step rowSkip) {
      counts.fill(0)
      var state = 0
      val rowOffset = y * width
      for (x in 0 until width) {
        val isDark = image[rowOffset + x]
        if (isDark) {
          if (state and 1 == 1) state++
          counts[state]++
        } else {
          if (state and 1 == 1) {
            counts[state]++
          } else {
            if (state == 4) {
              if (matchesFinderRatio(counts)) {
                val totalWidth = counts.sum()
                val centerX = x - counts[4] - counts[3] - counts[2] / 2f
                val centerY = crossCheckVertical(
                  image = image,
                  width = width,
                  height = height,
                  startY = y,
                  centerX = centerX.roundToInt(),
                  maxCount = counts[2],
                  originalTotal = totalWidth,
                )
                if (!centerY.isNaN()) {
                  val refinedX = crossCheckHorizontal(
                    image = image,
                    width = width,
                    height = height,
                    startX = centerX.roundToInt(),
                    centerY = centerY.roundToInt(),
                    maxCount = counts[2],
                    originalTotal = totalWidth,
                  )
                  if (!refinedX.isNaN() &&
                    crossCheckDiagonal(
                      image = image,
                      width = width,
                      height = height,
                      centerX = refinedX.roundToInt(),
                      centerY = centerY.roundToInt(),
                      maxCount = counts[2],
                      originalTotal = totalWidth,
                    )
                  ) {
                    val estModule = totalWidth / 7f
                    mergeFinderCandidate(clusters, refinedX, centerY, estModule)
                  }
                }
              }
              counts[0] = counts[2]
              counts[1] = counts[3]
              counts[2] = counts[4]
              counts[3] = 1
              counts[4] = 0
              state = 3
            } else {
              state++
              counts[state]++
            }
          }
        }
      }
    }
    return clusters
  }

  private fun matchesFinderRatio(counts: IntArray): Boolean {
    var total = 0
    for (i in 0..4) {
      val c = counts[i]
      if (c == 0) return false
      total += c
    }
    if (total < 7) return false
    val moduleSize = total / 7f
    val maxVariance = moduleSize * 0.65f
    return abs(moduleSize - counts[0]) < maxVariance &&
      abs(moduleSize - counts[1]) < maxVariance &&
      abs(3f * moduleSize - counts[2]) < 3f * maxVariance &&
      abs(moduleSize - counts[3]) < maxVariance &&
      abs(moduleSize - counts[4]) < maxVariance
  }

  private fun crossCheckVertical(
    image: BooleanArray,
    width: Int,
    height: Int,
    startY: Int,
    centerX: Int,
    maxCount: Int,
    originalTotal: Int,
  ): Float {
    if (centerX !in 0 until width) return Float.NaN
    val counts = IntArray(5)
    var y = startY
    while (y >= 0 && image[y * width + centerX]) {
      counts[2]++
      y--
    }
    if (y < 0) return Float.NaN
    while (y >= 0 && !image[y * width + centerX] && counts[1] <= maxCount) {
      counts[1]++
      y--
    }
    if (y < 0 || counts[1] > maxCount) return Float.NaN
    while (y >= 0 && image[y * width + centerX] && counts[0] <= maxCount) {
      counts[0]++
      y--
    }
    if (counts[0] > maxCount) return Float.NaN

    y = startY + 1
    while (y < height && image[y * width + centerX]) {
      counts[2]++
      y++
    }
    if (y == height) return Float.NaN
    while (y < height && !image[y * width + centerX] && counts[3] < maxCount) {
      counts[3]++
      y++
    }
    if (y == height || counts[3] >= maxCount) return Float.NaN
    while (y < height && image[y * width + centerX] && counts[4] < maxCount) {
      counts[4]++
      y++
    }
    if (counts[4] >= maxCount) return Float.NaN

    val total = counts.sum()
    if (5 * abs(total - originalTotal) >= 2 * originalTotal) return Float.NaN
    return if (matchesFinderRatio(counts)) {
      y - counts[4] - counts[3] - counts[2] / 2f
    } else {
      Float.NaN
    }
  }

  private fun crossCheckHorizontal(
    image: BooleanArray,
    width: Int,
    height: Int,
    startX: Int,
    centerY: Int,
    maxCount: Int,
    originalTotal: Int,
  ): Float {
    if (centerY !in 0 until height) return Float.NaN
    val rowOff = centerY * width
    val counts = IntArray(5)
    var x = startX
    while (x >= 0 && image[rowOff + x]) {
      counts[2]++
      x--
    }
    if (x < 0) return Float.NaN
    while (x >= 0 && !image[rowOff + x] && counts[1] <= maxCount) {
      counts[1]++
      x--
    }
    if (x < 0 || counts[1] > maxCount) return Float.NaN
    while (x >= 0 && image[rowOff + x] && counts[0] <= maxCount) {
      counts[0]++
      x--
    }
    if (counts[0] > maxCount) return Float.NaN

    x = startX + 1
    while (x < width && image[rowOff + x]) {
      counts[2]++
      x++
    }
    if (x == width) return Float.NaN
    while (x < width && !image[rowOff + x] && counts[3] < maxCount) {
      counts[3]++
      x++
    }
    if (x == width || counts[3] >= maxCount) return Float.NaN
    while (x < width && image[rowOff + x] && counts[4] < maxCount) {
      counts[4]++
      x++
    }
    if (counts[4] >= maxCount) return Float.NaN

    val total = counts.sum()
    if (5 * abs(total - originalTotal) >= originalTotal) return Float.NaN
    return if (matchesFinderRatio(counts)) {
      x - counts[4] - counts[3] - counts[2] / 2f
    } else {
      Float.NaN
    }
  }

  private fun crossCheckDiagonal(
    image: BooleanArray,
    width: Int,
    height: Int,
    centerX: Int,
    centerY: Int,
    maxCount: Int,
    originalTotal: Int,
  ): Boolean {
    val counts = IntArray(5)
    var i = 0
    while (centerY >= i && centerX >= i && image[(centerY - i) * width + (centerX - i)]) {
      counts[2]++
      i++
    }
    if (centerY < i || centerX < i) return false
    while (centerY >= i && centerX >= i && !image[(centerY - i) * width + (centerX - i)] && counts[1] <= maxCount) {
      counts[1]++
      i++
    }
    if (centerY < i || centerX < i || counts[1] > maxCount) return false
    while (centerY >= i && centerX >= i && image[(centerY - i) * width + (centerX - i)] && counts[0] <= maxCount) {
      counts[0]++
      i++
    }
    if (counts[0] > maxCount) return false

    i = 1
    while (centerY + i < height && centerX + i < width && image[(centerY + i) * width + (centerX + i)]) {
      counts[2]++
      i++
    }
    if (centerY + i >= height || centerX + i >= width) return false
    while (centerY + i < height && centerX + i < width && !image[(centerY + i) * width + (centerX + i)] && counts[3] < maxCount) {
      counts[3]++
      i++
    }
    if (centerY + i >= height || centerX + i >= width || counts[3] >= maxCount) return false
    while (centerY + i < height && centerX + i < width && image[(centerY + i) * width + (centerX + i)] && counts[4] < maxCount) {
      counts[4]++
      i++
    }
    if (counts[4] >= maxCount) return false

    val total = counts.sum()
    return abs(total - originalTotal) < 2 * originalTotal && matchesFinderRatio(counts)
  }

  private fun mergeFinderCandidate(
    clusters: MutableList<FinderCenter>,
    x: Float,
    y: Float,
    moduleSize: Float,
  ) {
    for (idx in clusters.indices) {
      val c = clusters[idx]
      val dist = sqrt((c.x - x) * (c.x - x) + (c.y - y) * (c.y - y))
      if (dist <= max(c.moduleSize, moduleSize) * 3.5f) {
        val total = c.count + 1
        clusters[idx] = FinderCenter(
          x = (c.x * c.count + x) / total,
          y = (c.y * c.count + y) / total,
          moduleSize = (c.moduleSize * c.count + moduleSize) / total,
          count = total,
        )
        return
      }
    }
    clusters.add(FinderCenter(x, y, moduleSize, 1))
  }

  private fun orderFinderTriple(
    a: FinderCenter,
    b: FinderCenter,
    c: FinderCenter,
  ): Triple<FinderCenter, FinderCenter, FinderCenter>? {
    val dAB = dist(a, b)
    val dBC = dist(b, c)
    val dAC = dist(a, c)

    val tl: FinderCenter
    var p1: FinderCenter
    var p2: FinderCenter
    val side1: Float
    val side2: Float
    val hyp: Float

    when {
      dBC >= dAB && dBC >= dAC -> {
        tl = a; p1 = b; p2 = c; side1 = dAB; side2 = dAC; hyp = dBC
      }
      dAC >= dAB && dAC >= dBC -> {
        tl = b; p1 = a; p2 = c; side1 = dAB; side2 = dBC; hyp = dAC
      }
      else -> {
        tl = c; p1 = a; p2 = b; side1 = dAC; side2 = dBC; hyp = dAB
      }
    }

    if (side1 < 12f || side2 < 12f) return null
    val ratio = max(side1, side2) / min(side1, side2)
    if (ratio > 1.45f) return null
    val pyth = sqrt(side1 * side1 + side2 * side2)
    if (abs(hyp - pyth) / pyth > 0.28f) return null

    val cross = (p1.x - tl.x) * (p2.y - tl.y) - (p1.y - tl.y) * (p2.x - tl.x)
    if (cross < 0f) {
      val tmp = p1
      p1 = p2
      p2 = tmp
    }
    // p1 is Top-Right (TR), p2 is Bottom-Left (BL)
    return Triple(tl, p1, p2)
  }

  private fun dist(a: FinderCenter, b: FinderCenter): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
  }

  private fun extractAndDecodeFromFinders(
    image: BooleanArray,
    width: Int,
    height: Int,
    tl: FinderCenter,
    tr: FinderCenter,
    bl: FinderCenter,
  ): String? {
    val avgModule = (tl.moduleSize + tr.moduleSize + bl.moduleSize) / 3f
    if (avgModule <= 0.5f) return null

    val modulesTop = dist(tl, tr) / avgModule
    val modulesLeft = dist(tl, bl) / avgModule
    val estDim = (((modulesTop + modulesLeft) / 2f) + 7f).roundToInt()
    val baseVersion = ((estDim - 17) + 2) / 4

    // Try the closest valid QR versions (e.g. V, V-1, V+1) in case of slight perspective foreshortening
    val candidateVersions = listOf(baseVersion, baseVersion - 1, baseVersion + 1)
      .filter { it in 1..10 }
      .distinct()

    for (version in candidateVersions) {
      val dim = 17 + 4 * version
      val brEstX = tr.x - tl.x + bl.x
      val brEstY = tr.y - tl.y + bl.y

      var alignX = brEstX
      var alignY = brEstY
      var bottomRightGridCoord = dim - 3.5f

      if (version >= 2) {
        val alignRatio = (dim - 7f) / (dim - 7f)
        val guessX = tl.x + (brEstX - tl.x) * ((dim - 6.5f - 3.5f) / (dim - 7f))
        val guessY = tl.y + (brEstY - tl.y) * ((dim - 6.5f - 3.5f) / (dim - 7f))
        val foundAlign = findAlignmentPatternNear(
          image = image,
          width = width,
          height = height,
          estX = guessX.roundToInt(),
          estY = guessY.roundToInt(),
          moduleSize = avgModule,
        )
        if (foundAlign != null) {
          alignX = foundAlign.first
          alignY = foundAlign.second
          bottomRightGridCoord = dim - 6.5f
        }
      }

      val matrix = samplePerspectiveGrid(
        image = image,
        width = width,
        height = height,
        dim = dim,
        u0 = 3.5f, v0 = 3.5f,
        u1 = dim - 3.5f, v1 = 3.5f,
        u2 = bottomRightGridCoord, v2 = bottomRightGridCoord,
        u3 = 3.5f, v3 = dim - 3.5f,
        x0 = tl.x, y0 = tl.y,
        x1 = tr.x, y1 = tr.y,
        x2 = alignX, y2 = alignY,
        x3 = bl.x, y3 = bl.y,
      ) ?: continue

      decodeQrMatrix(matrix)?.let { return it }
    }
    return null
  }

  private fun findAlignmentPatternNear(
    image: BooleanArray,
    width: Int,
    height: Int,
    estX: Int,
    estY: Int,
    moduleSize: Float,
  ): Pair<Float, Float>? {
    val radius = max(6, (moduleSize * 4f).roundToInt())
    val minX = max(2, estX - radius)
    val maxX = min(width - 3, estX + radius)
    val minY = max(2, estY - radius)
    val maxY = min(height - 3, estY + radius)
    val maxCount = max(2, (moduleSize * 2.2f).roundToInt())

    for (dy in 0..(maxY - minY)) {
      val y = estY + if (dy and 1 == 0) dy / 2 else -(dy + 1) / 2
      if (y !in minY..maxY) continue
      val rowOff = y * width
      val counts = IntArray(3)
      var state = 0
      for (x in minX..maxX) {
        val isDark = image[rowOff + x]
        if (isDark) {
          if (state == 1) {
            counts[1]++
          } else {
            if (state == 2) {
              if (matchesAlignmentRatio(counts, moduleSize)) {
                val cx = x - counts[2] - counts[1] / 2f
                val cy = crossCheckAlignmentVertical(image, width, height, y, cx.roundToInt(), maxCount, moduleSize)
                if (!cy.isNaN()) {
                  return cx to cy
                }
              }
              counts[0] = counts[2]
              counts[1] = 1
              counts[2] = 0
              state = 1
            } else {
              state = 1
              counts[1]++
            }
          }
        } else {
          if (state == 1) state = 2
          counts[state]++
        }
      }
    }
    return null
  }

  private fun matchesAlignmentRatio(counts: IntArray, moduleSize: Float): Boolean {
    val maxVar = moduleSize * 0.75f
    return counts[0] > 0 && counts[1] > 0 && counts[2] > 0 &&
      abs(counts[0] - moduleSize) <= maxVar &&
      abs(counts[1] - moduleSize) <= maxVar &&
      abs(counts[2] - moduleSize) <= maxVar
  }

  private fun crossCheckAlignmentVertical(
    image: BooleanArray,
    width: Int,
    height: Int,
    startY: Int,
    centerX: Int,
    maxCount: Int,
    moduleSize: Float,
  ): Float {
    if (centerX !in 0 until width) return Float.NaN
    val counts = IntArray(3)
    var y = startY
    while (y >= 0 && image[y * width + centerX] && counts[1] <= maxCount) {
      counts[1]++
      y--
    }
    if (y < 0 || counts[1] > maxCount) return Float.NaN
    while (y >= 0 && !image[y * width + centerX] && counts[0] <= maxCount) {
      counts[0]++
      y--
    }
    if (counts[0] > maxCount) return Float.NaN

    y = startY + 1
    while (y < height && image[y * width + centerX] && counts[1] <= maxCount) {
      counts[1]++
      y++
    }
    if (y == height || counts[1] > maxCount) return Float.NaN
    while (y < height && !image[y * width + centerX] && counts[2] <= maxCount) {
      counts[2]++
      y++
    }
    if (counts[2] > maxCount) return Float.NaN

    return if (matchesAlignmentRatio(counts, moduleSize)) {
      y - counts[2] - counts[1] / 2f
    } else {
      Float.NaN
    }
  }

  private fun samplePerspectiveGrid(
    image: BooleanArray,
    width: Int,
    height: Int,
    dim: Int,
    u0: Float, v0: Float,
    u1: Float, v1: Float,
    u2: Float, v2: Float,
    u3: Float, v3: Float,
    x0: Float, y0: Float,
    x1: Float, y1: Float,
    x2: Float, y2: Float,
    x3: Float, y3: Float,
  ): Array<BooleanArray>? {
    val transform = quadrilateralToQuadrilateral(
      u0, v0, u1, v1, u2, v2, u3, v3,
      x0, y0, x1, y1, x2, y2, x3, y3,
    ) ?: return null

    val matrix = Array(dim) { BooleanArray(dim) }
    for (r in 0 until dim) {
      val v = r + 0.5f
      for (c in 0 until dim) {
        val u = c + 0.5f
        val denom = transform[6] * u + transform[7] * v + transform[8]
        if (abs(denom) < 1e-6f) return null
        val px = ((transform[0] * u + transform[1] * v + transform[2]) / denom).roundToInt()
        val py = ((transform[3] * u + transform[4] * v + transform[5]) / denom).roundToInt()
        if (px !in 0 until width || py !in 0 until height) return null
        matrix[r][c] = image[py * width + px]
      }
    }
    return matrix
  }

  private fun squareToQuadrilateral(
    x0: Float, y0: Float,
    x1: Float, y1: Float,
    x2: Float, y2: Float,
    x3: Float, y3: Float,
  ): FloatArray? {
    val dx3 = x0 - x1 + x2 - x3
    val dy3 = y0 - y1 + y2 - y3
    if (abs(dx3) < 1e-5f && abs(dy3) < 1e-5f) {
      return floatArrayOf(
        x1 - x0, x2 - x1, x0,
        y1 - y0, y2 - y1, y0,
        0f, 0f, 1f,
      )
    }
    val dx1 = x1 - x2
    val dx2 = x3 - x2
    val dy1 = y1 - y2
    val dy2 = y3 - y2
    val denom = dx1 * dy2 - dx2 * dy1
    if (abs(denom) < 1e-6f) return null
    val a13 = (dx3 * dy2 - dx2 * dy3) / denom
    val a23 = (dx1 * dy3 - dx3 * dy1) / denom
    return floatArrayOf(
      x1 - x0 + a13 * x1, x3 - x0 + a23 * x3, x0,
      y1 - y0 + a13 * y1, y3 - y0 + a23 * y3, y0,
      a13, a23, 1f,
    )
  }

  private fun adjoint3x3(m: FloatArray): FloatArray {
    return floatArrayOf(
      m[4] * m[8] - m[5] * m[7], m[2] * m[7] - m[1] * m[8], m[1] * m[5] - m[2] * m[4],
      m[5] * m[6] - m[3] * m[8], m[0] * m[8] - m[2] * m[6], m[2] * m[3] - m[0] * m[5],
      m[3] * m[7] - m[4] * m[6], m[1] * m[6] - m[0] * m[7], m[0] * m[4] - m[1] * m[3],
    )
  }

  private fun multiply3x3(a: FloatArray, b: FloatArray): FloatArray {
    return floatArrayOf(
      a[0] * b[0] + a[1] * b[3] + a[2] * b[6],
      a[0] * b[1] + a[1] * b[4] + a[2] * b[7],
      a[0] * b[2] + a[1] * b[5] + a[2] * b[8],
      a[3] * b[0] + a[4] * b[3] + a[5] * b[6],
      a[3] * b[1] + a[4] * b[4] + a[5] * b[7],
      a[3] * b[2] + a[4] * b[5] + a[5] * b[8],
      a[6] * b[0] + a[7] * b[3] + a[8] * b[6],
      a[6] * b[1] + a[7] * b[4] + a[8] * b[7],
      a[6] * b[2] + a[7] * b[5] + a[8] * b[8],
    )
  }

  private fun quadrilateralToQuadrilateral(
    u0: Float, v0: Float,
    u1: Float, v1: Float,
    u2: Float, v2: Float,
    u3: Float, v3: Float,
    x0: Float, y0: Float,
    x1: Float, y1: Float,
    x2: Float, y2: Float,
    x3: Float, y3: Float,
  ): FloatArray? {
    val qToS = squareToQuadrilateral(u0, v0, u1, v1, u2, v2, u3, v3)?.let { adjoint3x3(it) }
      ?: return null
    val sToQ = squareToQuadrilateral(x0, y0, x1, y1, x2, y2, x3, y3) ?: return null
    return multiply3x3(sToQ, qToS)
  }

  /**
   * Decodes an extracted `dim x dim` boolean QR matrix (true = dark module).
   */
  fun decodeQrMatrix(matrix: Array<BooleanArray>): String? {
    val dim = matrix.size
    if (dim < 21 || (dim - 17) % 4 != 0) return null
    val version = (dim - 17) / 4
    if (version !in 1..10) return null

    // Read Format Info (15 bits) from both standard locations
    val formatInfo = readFormatInformation(matrix, dim) ?: return null
    val eccLevelIndex = (formatInfo ushr 3) and 0x03 // L=01(1), M=00(0), Q=11(3), H=10(2)
    val maskPattern = formatInfo and 0x07

    val isFunction = buildFunctionPatternMask(version, dim)
    val rawCodewords = readUnmaskedCodewords(matrix, isFunction, dim, maskPattern)
    val correctedData = deinterleaveAndCorrect(rawCodewords, version, eccLevelIndex) ?: return null
    return decodeDataBytes(correctedData, version)
  }

  private fun readFormatInformation(matrix: Array<BooleanArray>, dim: Int): Int? {
    // Location 1: around top-left finder pattern
    var bits1 = 0
    for (i in 0..5) bits1 = copyFormatBit(matrix, 8, i, bits1)
    bits1 = copyFormatBit(matrix, 8, 7, bits1)
    bits1 = copyFormatBit(matrix, 8, 8, bits1)
    bits1 = copyFormatBit(matrix, 7, 8, bits1)
    for (r in 5 downTo 0) bits1 = copyFormatBit(matrix, r, 8, bits1)

    // Location 2: bottom-left + top-right
    var bits2 = 0
    for (r in dim - 1 downTo dim - 7) bits2 = copyFormatBit(matrix, r, 8, bits2)
    for (c in dim - 8 until dim) bits2 = copyFormatBit(matrix, 8, c, bits2)

    return decodeFormatBits(bits1, bits2)
  }

  private fun copyFormatBit(matrix: Array<BooleanArray>, r: Int, c: Int, acc: Int): Int {
    return (acc shl 1) or if (matrix[r][c]) 1 else 0
  }

  private fun decodeFormatBits(masked1: Int, masked2: Int): Int? {
    var bestFormat = -1
    var bestDist = 4 // max allowed Hamming distance = 3
    val unmasked1 = masked1 xor 0x5412
    val unmasked2 = masked2 xor 0x5412

    for (entry in FORMAT_DECODE_TABLE) {
      val target = entry[0]
      val data = entry[1]
      val d1 = Integer.bitCount(unmasked1 xor target)
      if (d1 < bestDist) {
        bestDist = d1
        bestFormat = data
      }
      val d2 = Integer.bitCount(unmasked2 xor target)
      if (d2 < bestDist) {
        bestDist = d2
        bestFormat = data
      }
    }
    return if (bestFormat != -1) bestFormat else null
  }

  private fun buildFunctionPatternMask(version: Int, dim: Int): Array<BooleanArray> {
    val fn = Array(dim) { BooleanArray(dim) }

    fun markRect(r0: Int, c0: Int, h: Int, w: Int) {
      for (r in r0 until (r0 + h)) {
        if (r !in 0 until dim) continue
        for (c in c0 until (c0 + w)) {
          if (c in 0 until dim) fn[r][c] = true
        }
      }
    }

    // 3 Finder patterns + separators + format info around them
    markRect(0, 0, 9, 9)
    markRect(0, dim - 8, 9, 8)
    markRect(dim - 8, 0, 8, 9)

    // Timing patterns
    for (i in 0 until dim) {
      fn[6][i] = true
      fn[i][6] = true
    }

    // Alignment patterns for Version >= 2
    val alignCoords = ALIGNMENT_COORDS[version]
    for (r in alignCoords) {
      for (c in alignCoords) {
        // Skip if overlapping with the 3 finder corners
        if ((r <= 8 && c <= 8) || (r <= 8 && c >= dim - 8) || (r >= dim - 8 && c <= 8)) continue
        markRect(r - 2, c - 2, 5, 5)
      }
    }

    // Version info for Version >= 7
    if (version >= 7) {
      markRect(0, dim - 11, 6, 3)
      markRect(dim - 11, 0, 3, 6)
    }

    return fn
  }

  private fun readUnmaskedCodewords(
    matrix: Array<BooleanArray>,
    isFunction: Array<BooleanArray>,
    dim: Int,
    maskPattern: Int,
  ): IntArray {
    val result = ArrayList<Int>()
    var currentByte = 0
    var bitsRead = 0
    var readingUp = true

    var col = dim - 1
    while (col > 0) {
      if (col == 6) col-- // Skip vertical timing pattern column
      for (count in 0 until dim) {
        val row = if (readingUp) (dim - 1 - count) else count
        for (dx in 0..1) {
          val c = col - dx
          if (!isFunction[row][c]) {
            val maskedBit = matrix[row][c]
            val invert = shouldInvertMask(maskPattern, row, c)
            val bit = if (invert) !maskedBit else maskedBit
            currentByte = (currentByte shl 1) or if (bit) 1 else 0
            bitsRead++
            if (bitsRead == 8) {
              result.add(currentByte)
              currentByte = 0
              bitsRead = 0
            }
          }
        }
      }
      readingUp = !readingUp
      col -= 2
    }
    return result.toIntArray()
  }

  private fun shouldInvertMask(mask: Int, r: Int, c: Int): Boolean = when (mask) {
    0 -> (r + c) % 2 == 0
    1 -> r % 2 == 0
    2 -> c % 3 == 0
    3 -> (r + c) % 3 == 0
    4 -> ((r / 2) + (c / 3)) % 2 == 0
    5 -> ((r * c) % 2) + ((r * c) % 3) == 0
    6 -> (((r * c) % 2) + ((r * c) % 3)) % 2 == 0
    7 -> (((r + c) % 2) + ((r * c) % 3)) % 2 == 0
    else -> false
  }

  private fun deinterleaveAndCorrect(
    rawCodewords: IntArray,
    version: Int,
    eccLevelIndex: Int,
  ): ByteArray? {
    // eccLevelIndex from format bits: 1 = L (0), 0 = M (1), 3 = Q (2), 2 = H (3)
    val tableEccIdx = when (eccLevelIndex) {
      1 -> 0 // L
      0 -> 1 // M
      3 -> 2 // Q
      2 -> 3 // H
      else -> return null
    }
    val totalCodewords = TOTAL_CODEWORDS[version]
    if (rawCodewords.size < totalCodewords) return null

    val ecPerBlock = EC_CODEWORDS_PER_BLOCK[version][tableEccIdx]
    val numBlocks = NUM_ERROR_CORRECTION_BLOCKS[version][tableEccIdx]

    val numShortBlocks = numBlocks - (totalCodewords % numBlocks)
    val shortBlockTotalLen = totalCodewords / numBlocks
    val shortBlockDataLen = shortBlockTotalLen - ecPerBlock
    val longBlockDataLen = shortBlockDataLen + 1

    val blocksData = Array(numBlocks) { b ->
      IntArray(if (b < numShortBlocks) shortBlockDataLen else longBlockDataLen)
    }
    val blocksEcc = Array(numBlocks) { IntArray(ecPerBlock) }

    var rawIdx = 0
    for (i in 0 until shortBlockDataLen) {
      for (b in 0 until numBlocks) {
        if (rawIdx < rawCodewords.size) blocksData[b][i] = rawCodewords[rawIdx++]
      }
    }
    for (b in numShortBlocks until numBlocks) {
      if (rawIdx < rawCodewords.size) blocksData[b][shortBlockDataLen] = rawCodewords[rawIdx++]
    }
    for (i in 0 until ecPerBlock) {
      for (b in 0 until numBlocks) {
        if (rawIdx < rawCodewords.size) blocksEcc[b][i] = rawCodewords[rawIdx++]
      }
    }

    val totalDataBytes = blocksData.sumOf { it.size }
    val output = ByteArray(totalDataBytes)
    var outIdx = 0

    for (b in 0 until numBlocks) {
      val blockLen = blocksData[b].size + ecPerBlock
      val codewordBlock = IntArray(blockLen)
      System.arraycopy(blocksData[b], 0, codewordBlock, 0, blocksData[b].size)
      System.arraycopy(blocksEcc[b], 0, codewordBlock, blocksData[b].size, ecPerBlock)

      if (!reedSolomonCorrectBlock(codewordBlock, ecPerBlock)) {
        return null
      }
      for (i in 0 until blocksData[b].size) {
        output[outIdx++] = codewordBlock[i].toByte()
      }
    }
    return output
  }

  /**
   * Reed-Solomon error correction over GF(256) with primitive polynomial 0x11D.
   */
  private fun reedSolomonCorrectBlock(received: IntArray, twoS: Int): Boolean {
    val syndromes = IntArray(twoS)
    var allZero = true
    for (i in 0 until twoS) {
      var eval = 0
      val alphaPower = GF_EXP[i]
      for (c in received) {
        eval = gfMul(eval, alphaPower) xor (c and 0xFF)
      }
      syndromes[twoS - 1 - i] = eval
      if (eval != 0) allZero = false
    }
    if (allZero) return true

    // Euclidean algorithm to find error locator (sigma) and error evaluator (omega)
    var rLast = IntArray(twoS + 1).apply { this[0] = 1 }
    var r = syndromes.dropWhile { it == 0 }.toIntArray()
    var tLast = intArrayOf(0)
    var t = intArrayOf(1)

    while (r.size - 1 >= twoS / 2 && r.isNotEmpty()) {
      val rLastLast = rLast
      val tLastLast = tLast
      rLast = r
      tLast = t

      if (rLast.isEmpty() || rLast[0] == 0) return false
      r = rLastLast
      var q = intArrayOf(0)
      val dltInverse = gfInv(rLast[0])

      while (r.size >= rLast.size && r.isNotEmpty() && r[0] != 0) {
        val degDiff = r.size - rLast.size
        val scale = gfMul(r[0], dltInverse)
        val term = IntArray(degDiff + 1).apply { this[0] = scale }
        q = polyAdd(q, term)
        r = polyAdd(r, polyScaleAndShift(rLast, scale, degDiff))
      }
      t = polyAdd(polyMul(q, tLast), tLastLast)
      if (r.size >= rLast.size) return false
    }

    val sigmaTildeAtZero = if (t.isNotEmpty()) t[t.size - 1] else 0
    if (sigmaTildeAtZero == 0) return false
    val inverse = gfInv(sigmaTildeAtZero)
    val sigma = polyScale(t, inverse)
    val omega = polyScale(r, inverse)

    // Chien search for error locations
    val numErrors = sigma.size - 1
    if (numErrors == 0) return true
    val errorLocations = IntArray(numErrors)
    var e = 0
    for (i in 1 until 256) {
      if (polyEval(sigma, i) == 0 && e < numErrors) {
        errorLocations[e++] = gfInv(i)
      }
    }
    if (e != numErrors) return false

    // Forney algorithm for error magnitudes
    for (i in 0 until numErrors) {
      val xiInv = gfInv(errorLocations[i])
      var denom = 1
      for (j in 0 until numErrors) {
        if (i != j) {
          val term = gfMul(errorLocations[j], xiInv)
          val termPlus1 = term xor 1
          denom = gfMul(denom, termPlus1)
        }
      }
      if (denom == 0) return false
      val errMag = gfMul(polyEval(omega, xiInv), gfInv(denom))
      val pos = received.size - 1 - GF_LOG[errorLocations[i]]
      if (pos !in received.indices) return false
      received[pos] = received[pos] xor errMag
    }
    return true
  }

  private fun polyTrim(p: IntArray): IntArray {
    var firstNonZero = 0
    while (firstNonZero < p.size && p[firstNonZero] == 0) firstNonZero++
    return if (firstNonZero == p.size) intArrayOf() else p.copyOfRange(firstNonZero, p.size)
  }

  private fun polyAdd(a: IntArray, b: IntArray): IntArray {
    val ta = polyTrim(a)
    val tb = polyTrim(b)
    if (ta.isEmpty()) return tb
    if (tb.isEmpty()) return ta
    val (smaller, larger) = if (ta.size <= tb.size) ta to tb else tb to ta
    val res = larger.copyOf()
    val diff = larger.size - smaller.size
    for (i in smaller.indices) {
      res[i + diff] = res[i + diff] xor smaller[i]
    }
    return polyTrim(res)
  }

  private fun polyMul(a: IntArray, b: IntArray): IntArray {
    val ta = polyTrim(a)
    val tb = polyTrim(b)
    if (ta.isEmpty() || tb.isEmpty()) return intArrayOf()
    val res = IntArray(ta.size + tb.size - 1)
    for (i in ta.indices) {
      for (j in tb.indices) {
        res[i + j] = res[i + j] xor gfMul(ta[i], tb[j])
      }
    }
    return polyTrim(res)
  }

  private fun polyScale(p: IntArray, scalar: Int): IntArray {
    if (scalar == 0) return intArrayOf()
    val tp = polyTrim(p)
    return IntArray(tp.size) { gfMul(tp[it], scalar) }
  }

  private fun polyScaleAndShift(p: IntArray, scalar: Int, degDiff: Int): IntArray {
    if (scalar == 0) return intArrayOf()
    val tp = polyTrim(p)
    val out = IntArray(tp.size + degDiff)
    for (i in tp.indices) out[i] = gfMul(tp[i], scalar)
    return polyTrim(out)
  }

  private fun polyEval(p: IntArray, x: Int): Int {
    val tp = polyTrim(p)
    if (tp.isEmpty()) return 0
    var res = tp[0]
    for (i in 1 until tp.size) {
      res = gfMul(res, x) xor tp[i]
    }
    return res
  }

  private fun decodeDataBytes(data: ByteArray, version: Int): String? {
    var bitOffset = 0
    val totalBits = data.size * 8

    fun readBits(n: Int): Int {
      var res = 0
      for (i in 0 until n) {
        if (bitOffset >= totalBits) return 0
        val byteIdx = bitOffset ushr 3
        val bitIdx = 7 - (bitOffset and 7)
        val b = (data[byteIdx].toInt() ushr bitIdx) and 1
        res = (res shl 1) or b
        bitOffset++
      }
      return res
    }

    val sb = StringBuilder()
    val isVersion1To9 = version <= 9

    while (totalBits - bitOffset >= 4) {
      val mode = readBits(4)
      when (mode) {
        0x0 -> break // Terminator
        0x7 -> {
          // ECI assignment value
          val b1 = readBits(8)
          if (b1 and 0x80 != 0) {
            readBits(8)
            if (b1 and 0x40 != 0) readBits(8)
          }
        }
        0x1 -> {
          // Numeric Mode
          val countBits = if (isVersion1To9) 10 else 12
          var count = readBits(countBits)
          while (count >= 3) {
            val triple = readBits(10)
            if (triple >= 1000) return null
            sb.append(ALPHANUMERIC_CHARS[triple / 100])
            sb.append(ALPHANUMERIC_CHARS[(triple / 10) % 10])
            sb.append(ALPHANUMERIC_CHARS[triple % 10])
            count -= 3
          }
          if (count == 2) {
            val pair = readBits(7)
            if (pair >= 100) return null
            sb.append(ALPHANUMERIC_CHARS[pair / 10])
            sb.append(ALPHANUMERIC_CHARS[pair % 10])
          } else if (count == 1) {
            val single = readBits(4)
            if (single >= 10) return null
            sb.append(ALPHANUMERIC_CHARS[single])
          }
        }
        0x2 -> {
          // Alphanumeric Mode
          val countBits = if (isVersion1To9) 9 else 11
          var count = readBits(countBits)
          while (count > 1) {
            val v = readBits(11)
            val c1 = v / 45
            val c2 = v % 45
            if (c1 >= ALPHANUMERIC_CHARS.size || c2 >= ALPHANUMERIC_CHARS.size) return null
            sb.append(ALPHANUMERIC_CHARS[c1])
            sb.append(ALPHANUMERIC_CHARS[c2])
            count -= 2
          }
          if (count == 1) {
            val c1 = readBits(6)
            if (c1 >= ALPHANUMERIC_CHARS.size) return null
            sb.append(ALPHANUMERIC_CHARS[c1])
          }
        }
        0x4 -> {
          // Byte Mode (UTF-8)
          val countBits = if (isVersion1To9) 8 else 16
          val count = readBits(countBits)
          if (bitOffset + count * 8 > totalBits) return null
          val bytes = ByteArray(count) { readBits(8).toByte() }
          sb.append(String(bytes, Charsets.UTF_8))
        }
        else -> return null
      }
    }

    return sb.toString().takeIf { it.isNotEmpty() }
  }

  private val GF_EXP = IntArray(512)
  private val GF_LOG = IntArray(256)

  init {
    var x = 1
    for (i in 0 until 255) {
      GF_EXP[i] = x
      GF_LOG[x] = i
      x = x shl 1
      if (x and 0x100 != 0) {
        x = x xor 0x11D
      }
    }
    for (i in 255 until 512) {
      GF_EXP[i] = GF_EXP[i - 255]
    }
  }

  private fun gfMul(a: Int, b: Int): Int {
    if (a == 0 || b == 0) return 0
    return GF_EXP[GF_LOG[a and 0xFF] + GF_LOG[b and 0xFF]]
  }

  private fun gfInv(a: Int): Int {
    if (a == 0) return 0
    return GF_EXP[255 - GF_LOG[a and 0xFF]]
  }

  private val ALPHANUMERIC_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:".toCharArray()

  private val FORMAT_DECODE_TABLE = arrayOf(
    intArrayOf(0x5412, 0x00), intArrayOf(0x5125, 0x01), intArrayOf(0x5E7C, 0x02), intArrayOf(0x5B4B, 0x03),
    intArrayOf(0x45F9, 0x04), intArrayOf(0x40CE, 0x05), intArrayOf(0x4F97, 0x06), intArrayOf(0x4AA0, 0x07),
    intArrayOf(0x77C4, 0x08), intArrayOf(0x72F3, 0x09), intArrayOf(0x7DAA, 0x0A), intArrayOf(0x789D, 0x0B),
    intArrayOf(0x662F, 0x0C), intArrayOf(0x6318, 0x0D), intArrayOf(0x6C41, 0x0E), intArrayOf(0x6976, 0x0F),
    intArrayOf(0x1689, 0x10), intArrayOf(0x13BE, 0x11), intArrayOf(0x1CE7, 0x12), intArrayOf(0x19D0, 0x13),
    intArrayOf(0x0762, 0x14), intArrayOf(0x0255, 0x15), intArrayOf(0x0D0C, 0x16), intArrayOf(0x083B, 0x17),
    intArrayOf(0x355F, 0x18), intArrayOf(0x3068, 0x19), intArrayOf(0x3F31, 0x1A), intArrayOf(0x3A06, 0x1B),
    intArrayOf(0x24B4, 0x1C), intArrayOf(0x2183, 0x1D), intArrayOf(0x2EDA, 0x1E), intArrayOf(0x2BED, 0x1F),
  ).map { intArrayOf(it[0] xor 0x5412, it[1]) }.toTypedArray()

  private val ALIGNMENT_COORDS = arrayOf(
    intArrayOf(),
    intArrayOf(),
    intArrayOf(6, 18),
    intArrayOf(6, 22),
    intArrayOf(6, 26),
    intArrayOf(6, 30),
    intArrayOf(6, 34),
    intArrayOf(6, 22, 38),
    intArrayOf(6, 24, 42),
    intArrayOf(6, 26, 46),
    intArrayOf(6, 28, 50),
  )

  private val TOTAL_CODEWORDS = intArrayOf(
    0, 26, 44, 70, 100, 134, 172, 196, 242, 292, 346,
  )

  // [version][L=0, M=1, Q=2, H=3]
  private val EC_CODEWORDS_PER_BLOCK = arrayOf(
    intArrayOf(),
    intArrayOf(7, 10, 13, 17),
    intArrayOf(10, 16, 22, 28),
    intArrayOf(15, 26, 18, 22),
    intArrayOf(20, 18, 26, 16),
    intArrayOf(26, 24, 18, 22),
    intArrayOf(18, 16, 24, 28),
    intArrayOf(20, 18, 18, 26),
    intArrayOf(24, 22, 22, 26),
    intArrayOf(30, 22, 20, 24),
    intArrayOf(18, 26, 24, 28),
  )

  // [version][L=0, M=1, Q=2, H=3]
  private val NUM_ERROR_CORRECTION_BLOCKS = arrayOf(
    intArrayOf(),
    intArrayOf(1, 1, 1, 1),
    intArrayOf(1, 1, 1, 1),
    intArrayOf(1, 1, 2, 2),
    intArrayOf(1, 2, 2, 4),
    intArrayOf(1, 2, 4, 4),
    intArrayOf(2, 4, 4, 4),
    intArrayOf(2, 4, 6, 5),
    intArrayOf(2, 4, 6, 6),
    intArrayOf(2, 5, 8, 8),
    intArrayOf(4, 5, 8, 8),
  )
}
