package com.aiaa4435.camera.detect

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 显著性检测：不依赖任何预训练模型，纯算法找"视觉上最突出的区域"。
 *
 * ## 为什么不用物体检测
 *
 * ML Kit 的通用物体检测训练目标是"找出图里有什么物体"（COCO 80 类）。
 * 实测日志证明它**没有"主体"这个概念**——同一场景里框宽能从 0.44 跳到 0.94。
 *
 * 苹果的 `VNGenerateAttentionBasedSaliencyImageRequest` 回答的是
 * "**人眼最先看哪里**"——这才是"主体"的定义。
 *
 * ## 算法设计（三个关键改进）
 *
 * ### 1. 边界背景建模（而不是全图均值）
 *
 * 朴素做法用"全图平均色"当背景。但真实照片里天空往往占半屏，
 * 均值会被天空主导，导致"和天空不一样的东西"全被判为显著（包括所有地面）。
 *
 * 这里假设**画面边框大概率是背景**（构图常识：主体很少贴边），
 * 取四条边带的像素统计背景色，显著性 = 与**背景**的差异。
 *
 * ### 2. 颜色对比度（不只是灰度）
 *
 * 很多"显著"是颜色差异：蓝天上的人、绿叶中的红花。
 * 只用灰度会把"亮度相近但颜色不同"的物体漏掉。
 * 这里用 RGB 三通道分别比较。
 *
 * ### 3. 多尺度（取最大值）
 *
 * 主体可能很大（占 60%）也可能很小（占 10%）。
 * 固定网格尺度必然顾此失彼。这里同时在粗、中、细三个尺度上算，
 * 每个位置取各尺度的**最大值**——任何尺度下突出的区域都会被保留。
 */
object SaliencyDetector {

    data class Result(
        /** 主体框（归一化），null = 没找到突出区域 */
        val subject: Subject?,
        /** 显著性图，宽×高，值域 0..1，行优先 */
        val map: FloatArray,
        val mapW: Int,
        val mapH: Int,
        /** 最高显著性值，用来判断"这个场景有没有主体" */
        val peak: Float
    )

    /**
     * **归一化前**的原始峰值下限。
     *
     * 为什么不能用归一化后的值判断：归一化会把任意小的噪声拉伸到 1.0，
     * 纯色画面也会"看起来有主体"。这个阈值作用在归一化**之前**，
     * 反映画面真实的对比强度。
     *
     * 取值依据：真实场景（有物体）的原始峰值通常在 0.25 以上；
     * 纯色/极低对比画面在 0.05 以下。0.12 是安全的分界。
     */
    const val MIN_RAW_PEAK = 0.12f

    /**
     * 框内外最小色差（RGB 欧氏距离）。
     *
     * 低于这个值说明"框内和框外几乎一样"，不是真主体。
     * 纯色画面上这个值接近 0。
     */
    const val MIN_CONTRAST = 18f

    /** 三个尺度的网格数：粗 / 中 / 细 */
    private val SCALES = intArrayOf(12, 20, 32)

    /**
     * 用 RGB 三通道计算。传入 ARGB 像素数组。
     */
    fun detect(pixels: IntArray, w: Int, h: Int): Result {
        if (w < 8 || h < 8 || pixels.size < w * h) {
            return Result(null, FloatArray(0), 0, 0, 0f)
        }

        val r = IntArray(w * h)
        val g = IntArray(w * h)
        val b = IntArray(w * h)
        for (i in 0 until w * h) {
            val p = pixels[i]
            r[i] = (p shr 16) and 0xFF
            g[i] = (p shr 8) and 0xFF
            b[i] = p and 0xFF
        }

        // 灰度通道，给边缘密度用
        val gray = IntArray(w * h)
        for (i in 0 until w * h) {
            gray[i] = (r[i] * 299 + g[i] * 587 + b[i] * 114) / 1000
        }
        return detectChannels(r, g, b, gray, w, h)
    }

    private fun detectChannels(
        r: IntArray, g: IntArray, b: IntArray, gray: IntArray, w: Int, h: Int
    ): Result {
        val bg = estimateBackground(r, g, b, w, h)

        // 最细网格用于定位，所有尺度参与原始峰值的估计。
        var refW = 0
        var refH = 0
        var refCell = 1
        var merged: FloatArray? = null
        // 归一化前的最大原始强度（判断"画面有没有真实对比"用这个）
        var rawPeak = 0f

        for (scale in SCALES) {
            val cell = max(1, min(w, h) / scale)
            val gw = (w / cell).coerceAtLeast(4)
            val gh = (h / cell).coerceAtLeast(4)

            val contrast = colorContrast(r, g, b, w, h, gw, gh, cell, bg)
            val density = edgeDensity(gray, w, h, gw, gh, cell)

            val map = FloatArray(gw * gh)
            var localPeak = 0f
            for (gy in 0 until gh) {
                for (gx in 0 until gw) {
                    val idx = gy * gw + gx
                    val c = contrast[idx]
                    val e = density[idx]

                    // 中心偏置：构图常识，弱加权（边缘仍保留 55%）
                    val nx = (gx + 0.5f) / gw
                    val ny = (gy + 0.5f) / gh
                    val dx = nx - 0.5f
                    val dy = ny - 0.5f
                    val dist = sqrt(dx * dx + dy * dy) / 0.707f
                    val center = 1f - dist * 0.45f

                    val s = (c * 0.58f + e * 0.30f) * center
                    map[idx] = s
                    if (s > localPeak) localPeak = s
                }
            }

            // 归一化前先记下**原始强度**，这个值才反映"画面到底有没有真实对比"。
            // 归一化只是为了让 map 值域落在 0..1 方便可视化，
            // 但归一化后峰值永远是 1.0——用它判断"有没有主体"会完全失效。
            rawPeak = max(rawPeak, localPeak)

            if (localPeak > 1e-4f) {
                for (i in map.indices) map[i] = (map[i] / localPeak).coerceIn(0f, 1f)
            }

            // 用最细尺度作为输出图（信息最全）；其余尺度只参与峰值统计
            if (merged == null || gw * gh >= refW * refH) {
                merged = map
                refW = gw
                refH = gh
                refCell = cell
            }
        }

        val finalMap = merged ?: return Result(null, FloatArray(0), 0, 0, 0f)

        // ========== 防线 1：绝对显著性下限 ==========
        // 纯色 / 低对比画面里，噪声被归一化放大成"满值"，
        // 用**归一化前**的原始强度判断才是对的。
        if (rawPeak < MIN_RAW_PEAK) {
            return Result(null, finalMap, refW, refH, rawPeak)
        }

        val thresh = otsuThreshold(finalMap)
        val candidate = extractBox(finalMap, refW, refH, refCell, w, h, thresh)
            ?: return Result(null, finalMap, refW, refH, rawPeak)

        // ========== 防线 2：框内外对比度检验 ==========
        // 真正的"主体"应该和周围有可见差异。
        // 纯色画面里即使框出了某块区域，框内外的平均色也几乎一样。
        val (insideMean, outsideMean) = regionMeans(r, g, b, w, h, candidate)
        val diff = kotlin.math.sqrt(
            (insideMean.r - outsideMean.r).let { it * it } +
                (insideMean.g - outsideMean.g).let { it * it } +
                (insideMean.b - outsideMean.b).let { it * it }
        )
        if (diff < MIN_CONTRAST) {
            return Result(null, finalMap, refW, refH, rawPeak)
        }

        val refined = refineEdges(candidate, gray, w, h, refCell)
        val contrastStrength = (diff / (255f * sqrt(3f))).coerceIn(0f, 1f)
        return Result(refined.copy(confidence = contrastStrength), finalMap, refW, refH, rawPeak)
    }

    /** 一个区域的平均 RGB */
    private class Rgb(val r: Float, val g: Float, val b: Float)

    /**
     * 计算主体框内 / 框外的平均颜色。
     *
     * 用于判定"这块区域是不是真的和周围不一样"。
     * 纯色画面上，框内外的均值会几乎相同（差异接近 0）。
     */
    private fun regionMeans(
        r: IntArray, g: IntArray, b: IntArray,
        w: Int, h: Int, s: Subject
    ): Pair<Rgb, Rgb> {
        val l = (s.left * w).toInt().coerceIn(0, w - 1)
        val rt = (s.right * w).toInt().coerceIn(0, w - 1)
        val t = (s.top * h).toInt().coerceIn(0, h - 1)
        val bt = (s.bottom * h).toInt().coerceIn(0, h - 1)

        var ir = 0L; var ig = 0L; var ib = 0L; var ic = 0
        var or = 0L; var og = 0L; var ob = 0L; var oc = 0

        // 采样步长：不需要逐像素
        val step = kotlin.math.max(1, w / 80)
        var y = 0
        while (y < h) {
            val row = y * w
            var x = 0
            while (x < w) {
                val i = row + x
                val inside = x in l..rt && y in t..bt
                if (inside) {
                    ir += r[i]; ig += g[i]; ib += b[i]; ic++
                } else {
                    or += r[i]; og += g[i]; ob += b[i]; oc++
                }
                x += step
            }
            y += step
        }

        val inMean = if (ic > 0) Rgb(ir.toFloat()/ic, ig.toFloat()/ic, ib.toFloat()/ic) else Rgb(128f,128f,128f)
        val outMean = if (oc > 0) Rgb(or.toFloat()/oc, og.toFloat()/oc, ob.toFloat()/oc) else inMean
        return inMean to outMean
    }

    /** 兼容接口：灰度输入。内部转成 R=G=B 走同一条路径。 */
    fun detect(grayBytes: ByteArray, w: Int, h: Int): Result {
        if (w < 8 || h < 8 || grayBytes.size < w * h) {
            return Result(null, FloatArray(0), 0, 0, 0f)
        }
        val gray = IntArray(w * h) { grayBytes[it].toInt() and 0xFF }
        return detectChannels(gray, gray, gray, gray, w, h)
    }

    private class Bg(val r: Float, val g: Float, val b: Float)

    /**
     * 从四条边带估计背景色。
     *
     * 依据：主体很少贴满画面边缘，所以边缘更可能是背景。
     */
    private fun estimateBackground(
        r: IntArray, g: IntArray, b: IntArray, w: Int, h: Int
    ): Bg {
        val band = max(2, min(w, h) / 12)
        var sr = 0L; var sg = 0L; var sb = 0L; var n = 0

        for (y in 0 until h) {
            val isEdgeRow = y < band || y >= h - band
            if (isEdgeRow) {
                for (x in 0 until w) {
                    val i = y * w + x
                    sr += r[i]; sg += g[i]; sb += b[i]; n++
                }
            } else {
                for (x in 0 until band) {
                    val i = y * w + x
                    sr += r[i]; sg += g[i]; sb += b[i]; n++
                }
                for (x in (w - band) until w) {
                    val i = y * w + x
                    sr += r[i]; sg += g[i]; sb += b[i]; n++
                }
            }
        }

        return if (n == 0) Bg(128f, 128f, 128f)
        else Bg(sr.toFloat() / n, sg.toFloat() / n, sb.toFloat() / n)
    }

    /**
     * 颜色对比度：块与**背景色**的 RGB 距离 + 块内亮度方差。
     *
     * 用 RGB 距离能捕捉"亮度相近但颜色不同"（灰墙前的橙子）。
     */
    private fun colorContrast(
        r: IntArray, g: IntArray, b: IntArray,
        w: Int, h: Int, gw: Int, gh: Int, cell: Int, bg: Bg
    ): FloatArray {
        val out = FloatArray(gw * gh)
        val maxDist = sqrt(3f * 255f * 255f)

        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                var sr = 0f; var sg = 0f; var sb = 0f
                var sumL = 0f; var sumL2 = 0f
                var count = 0
                val x0 = gx * cell
                val y0 = gy * cell

                for (y in y0 until min(y0 + cell, h)) {
                    val rowBase = y * w
                    for (x in x0 until min(x0 + cell, w)) {
                        val i = rowBase + x
                        sr += r[i]; sg += g[i]; sb += b[i]
                        val l = (r[i] * 299 + g[i] * 587 + b[i] * 114) / 1000f
                        sumL += l; sumL2 += l * l
                        count++
                    }
                }
                if (count == 0) continue

                val mr = sr / count; val mg = sg / count; val mb = sb / count
                val dr = mr - bg.r; val dg = mg - bg.g; val db = mb - bg.b
                val dist = sqrt(dr * dr + dg * dg + db * db) / maxDist

                val meanL = sumL / count
                val varL = (sumL2 / count) - meanL * meanL
                val varNorm = min(1f, sqrt(max(0f, varL)) / 42f)

                out[gy * gw + gx] = (min(1f, dist * 2.2f) * 0.65f + varNorm * 0.35f)
            }
        }
        return out
    }

    /** 边缘密度：块内相邻像素梯度均值，归一化 */
    private fun edgeDensity(
        gray: IntArray, w: Int, h: Int, gw: Int, gh: Int, cell: Int
    ): FloatArray {
        val out = FloatArray(gw * gh)
        var peak = 1f

        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                var acc = 0f
                var count = 0
                val x0 = gx * cell
                val y0 = gy * cell
                for (y in y0 until min(y0 + cell, h)) {
                    val rowBase = y * w
                    for (x in x0 until min(x0 + cell, w)) {
                        val v = gray[rowBase + x]
                        if (x + 1 < w) acc += abs(v - gray[rowBase + x + 1])
                        if (y + 1 < h) acc += abs(v - gray[(y + 1) * w + x])
                        count += 2
                    }
                }
                if (count == 0) continue
                val d = acc / count
                out[gy * gw + gx] = d
                if (d > peak) peak = d
            }
        }

        for (i in out.indices) out[i] = (out[i] / peak).coerceIn(0f, 1f)
        return out
    }

    /** 大津法：自动找前景/背景分界阈值 */
    private fun otsuThreshold(map: FloatArray): Float {
        val bins = 64
        val hist = IntArray(bins)
        for (v in map) {
            hist[(v * (bins - 1)).toInt().coerceIn(0, bins - 1)]++
        }
        val total = map.size
        var sum = 0.0
        for (i in 0 until bins) sum += i.toDouble() * hist[i]

        var sumB = 0.0
        var wB = 0
        var maxVar = -1.0
        var best = bins / 2

        for (t in 0 until bins) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > maxVar) { maxVar = between; best = t }
        }
        return (best + 1).toFloat() / bins
    }

    /**
     * 从显著性图提取主体框。
     *
     * ## 为什么不直接用"所有强响应网格的包围盒"
     *
     * 早期版本这么做，结果在多主体场景下出了问题：画面左右各有一个明显物体时，
     * 包围盒会把两者全框进去，宽度达到 0.93——等于框住了整个画面（单测抓到了）。
     *
     * 用户要的是**一个**主体，不是"所有显眼的东西"。
     *
     * ## 现在的做法：先找种子，再生长
     *
     * 1. 找全局最显著的那个网格作为**种子**（这就是用户最可能在看的东西）；
     * 2. 从种子向相邻网格**生长**，只吸收"显著度足够高"且**连在一起**的；
     * 3. 生长出来的连通区域才是主体框。
     *
     * 这样左右两个分离的物体会各自成为独立区域，我们只取种子所在的那个，
     * 另一个不会把框撑大。
     */
    private fun extractBox(
        map: FloatArray, gw: Int, gh: Int, cell: Int, w: Int, h: Int, thresh: Float
    ): Subject? {
        if (map.isEmpty()) return null

        // 1. 找种子：全局最大值
        var seedIdx = -1
        var seedVal = -1f
        for (i in map.indices) {
            if (map[i] > seedVal) { seedVal = map[i]; seedIdx = i }
        }
        if (seedIdx < 0 || seedVal < thresh) return null

        // 2. 从种子生长，**只吸收显著度接近种子的相邻网格**。
        //
        // 关键修正：早期版本只检查 `map[idx] >= thresh`（绝对阈值），
        // 结果高光桌面这类"中等显著度但面积很大"的背景也被吸进来，
        // 框会从瓶子一路扩到桌面（实拍截图里出现过）。
        //
        // 改成相对种子生长：只吸收 >= 种子值 × 0.55 的网格。
        // 0.55 是折中值——再高（0.62）会让大面积主体（占画面 70% 的物体）
        // 因为内部显著度不均匀而被切掉一块，框会偏。
        val growThresh = kotlin.math.max(thresh * 0.8f, seedVal * 0.55f)

        val visited = BooleanArray(gw * gh)
        val stack = ArrayDeque<Int>()
        stack.addLast(seedIdx)
        visited[seedIdx] = true

        var minX = Int.MAX_VALUE; var maxX = Int.MIN_VALUE
        var minY = Int.MAX_VALUE; var maxY = Int.MIN_VALUE
        var count = 0

        while (stack.isNotEmpty()) {
            val idx = stack.removeLast()
            val gx = idx % gw
            val gy = idx / gw
            count++
            if (gx < minX) minX = gx
            if (gx > maxX) maxX = gx
            if (gy < minY) minY = gy
            if (gy > maxY) maxY = gy

            // 4 邻域
            if (gx > 0)      tryPush(stack, visited, map, growThresh, idx - 1)
            if (gx < gw - 1) tryPush(stack, visited, map, growThresh, idx + 1)
            if (gy > 0)      tryPush(stack, visited, map, growThresh, idx - gw)
            if (gy < gh - 1) tryPush(stack, visited, map, growThresh, idx + gw)
        }

        if (count == 0) return null

        // 网格索引映回实际像素，右/下边界是包含最后一格后的开区间。
        val left = ((minX - 1) * cell).coerceAtLeast(0).toFloat() / w
        val right = ((maxX + 2) * cell).coerceAtMost(w).toFloat() / w
        val top = ((minY - 1) * cell).coerceAtLeast(0).toFloat() / h
        val bottom = ((maxY + 2) * cell).coerceAtMost(h).toFloat() / h

        if (right <= left || bottom <= top) return null

        val area = (right - left) * (bottom - top)
        if (area < 0.004f) return null      // 太小 = 噪声
        if (area > 0.94f) return null       // 太大 = 整屏显著，等于没主体

        return Subject(
            left = left, top = top, right = right, bottom = bottom,
            label = "显著区域"
        )
    }

    /** Refine each coarse side only when a consistent luma edge supports moving it. */
    private fun refineEdges(s: Subject, gray: IntArray, width: Int, height: Int, cell: Int): Subject {
        val left = kotlin.math.round(s.left * width).toInt()
        val top = kotlin.math.round(s.top * height).toInt()
        val right = kotlin.math.round(s.right * width).toInt()
        val bottom = kotlin.math.round(s.bottom * height).toInt()
        val insetY = (bottom - top) / 5
        val insetX = (right - left) / 5
        val radius = 2 * cell
        val refined = s.copy(
            left = edgeNear(gray, 1, width, width, left, top + insetY, bottom - insetY, radius).toFloat() / width,
            right = edgeNear(gray, 1, width, width, right, top + insetY, bottom - insetY, radius).toFloat() / width,
            top = edgeNear(gray, width, 1, height, top, left + insetX, right - insetX, radius).toFloat() / height,
            bottom = edgeNear(gray, width, 1, height, bottom, left + insetX, right - insetX, radius).toFloat() / height
        )
        return if (refined.width > 0f && refined.height > 0f && refined.area >= 0.004f) refined else s
    }

    private fun edgeNear(
        gray: IntArray, axisStride: Int, acrossStride: Int, axisSize: Int,
        side: Int, spanStart: Int, spanEnd: Int, radius: Int
    ): Int {
        if (side == 0 || side == axisSize || spanEnd - spanStart < 4) return side
        val length = spanEnd - spanStart
        var best = side
        var bestStrength = 0f
        for (at in max(1, side - radius)..min(axisSize - 1, side + radius)) {
            var sum = 0
            var positive = 0
            var negative = 0
            for (across in spanStart until spanEnd) {
                val i = across * acrossStride + at * axisStride
                val delta = gray[i] - gray[i - axisStride]
                sum += delta
                if (delta >= 15) positive++
                if (delta <= -15) negative++
            }
            val strength = abs(sum).toFloat() / length
            if (max(positive, negative) * 10 < length * 6 || strength < 15f) continue
            val rankedStrength = strength / (1f + abs(at - side) * 0.03f)
            if (rankedStrength > bestStrength) {
                best = at
                bestStrength = rankedStrength
            }
        }
        return best
    }

    private fun tryPush(
        stack: ArrayDeque<Int>,
        visited: BooleanArray,
        map: FloatArray,
        thresh: Float,
        idx: Int
    ) {
        if (visited[idx]) return
        if (map[idx] < thresh) return
        visited[idx] = true
        stack.addLast(idx)
    }
}
