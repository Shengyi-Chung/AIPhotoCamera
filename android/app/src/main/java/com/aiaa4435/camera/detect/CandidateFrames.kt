package com.aiaa4435.camera.detect

import kotlin.math.max
import kotlin.math.min

/**
 * 候选构图生成。
 *
 * ## 为什么给候选而不是给指令
 *
 * SmartEye（CHI '19）的核心交互是：底部列出几个候选构图，用户点选。
 *
 * 论文用户访谈原话：
 * > "The five recommended compositions are sometimes so satisfying that I can't even make a choice."
 * > "I felt like I was getting better at taking photos with this feature."
 *
 * 相比"让 AI 告诉你往哪挪"，候选列表的优势：
 * - **保持用户主导权**：AI 提供选项，人做决定
 * - **容错**：某个候选不好，用户选别的就行，不会破坏信任
 * - **可探索**：用户能看到"原来还可以这样拍"
 *
 * ## 生成策略
 *
 * 基于显著区域的位置，生成若干"如果把主体放到好位置"的取景框。
 * 每个候选框代表一种构图选择，用户移动手机构建出对应的画面。
 */
object CandidateFrames {

    /** 一个候选构图 */
    data class Candidate(
        /** 推荐取景区域（归一化 0..1） */
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        /** 这个候选的构图名称 */
        val name: String,
        /** 预期得分 0..100 */
        val score: Int
    )

    /**
     * 生成候选构图。
     *
     * @param salient 当前显著区域，null = 没有明确主体
     * @param horizonAngle 当前水平线角度
     * @param horizonValid 当前水平线是否可信
     */
    fun generate(
        salient: Subject?,
        horizonAngle: Float = 0f,
        horizonValid: Boolean = false
    ): List<Candidate> {
        if (salient == null) return emptyList()

        val current = Candidate(
            left = 0f, top = 0f, right = 1f, bottom = 1f,
            name = "当前",
            score = CompositionScorer.score(salient, horizonAngle, horizonValid).total
        )
        val alternatives = listOf(
            placeAt(salient, 0.5f, 0.5f, "居中", horizonAngle, horizonValid),
            placeAt(salient, 1f / 3f, 1f / 3f, "三分法·左上", horizonAngle, horizonValid),
            placeAt(salient, 2f / 3f, 1f / 3f, "三分法·右上", horizonAngle, horizonValid),
            placeAt(salient, 1f / 3f, 2f / 3f, "三分法·左下", horizonAngle, horizonValid),
            placeAt(salient, 2f / 3f, 2f / 3f, "三分法·右下", horizonAngle, horizonValid)
        )
        val distinct = mutableListOf(current)
        for (candidate in alternatives.sortedByDescending { it.score }) {
            if (distinct.none { overlap(it, candidate) >= 0.95f }) distinct.add(candidate)
        }
        return distinct.sortedByDescending { it.score }.take(3)
    }

    private fun overlap(a: Candidate, b: Candidate): Float {
        val intersection = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f) *
            (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0f)
        val union = (a.right - a.left) * (a.bottom - a.top) +
            (b.right - b.left) * (b.bottom - b.top) - intersection
        return intersection / union
    }

    /**
     * 计算"如果希望主体中心落在 (tx, ty)，取景框应该在哪"。
     *
     * 取景框保持当前预览的实际宽高比，主体的目标位置是 (tx, ty)。
     * 框不能超出画面。
     */
    private fun placeAt(
        s: Subject, tx: Float, ty: Float, name: String, horizonAngle: Float, horizonValid: Boolean
    ): Candidate {
        val span = (maxOf(s.width, s.height) / 0.42f).coerceIn(0.40f, 1f)

        // 框左上角：让主体中心落在框内的 (tx, ty) 处
        val left = (s.cx - tx * span).coerceIn(0f, 1f - span)
        val top = (s.cy - ty * span).coerceIn(0f, 1f - span)
        val right = (left + span).coerceAtMost(1f)
        val bottom = (top + span).coerceAtMost(1f)

        // 按这个框重算得分：把主体映射到框内坐标再评
        val projected = Subject(
            left = (s.left - left) / span,
            top = (s.top - top) / span,
            right = (s.right - left) / span,
            bottom = (s.bottom - top) / span
        )
        val sc = CompositionScorer.score(projected, horizonAngle, horizonValid)

        return Candidate(left, top, right, bottom, name, sc.total)
    }
}
