package stt.diarization.eval

/** One stretch of speech of [speaker], from [startMs] to [endMs] (half-open, whole milliseconds). */
internal data class LabelledSpan<L : Comparable<L>>(
    val speaker: L,
    val startMs: Long,
    val endMs: Long,
)

/**
 * The scores of one hypothesis against one reference (roadmap item 83's metric definitions), or of several pooled by
 * [aggregateScores].
 *
 * [scoredMs] is the reference time with exactly one reference speaker outside the collars; [attributedMs] the part of it
 * with exactly one hypothesis speaker; [confusedMs] the attributed time whose hypothesis speaker is not the one the
 * optimal one-to-one mapping gives its reference speaker; [purityMs] ([coverageMs]) the largest overlap per hypothesis
 * (reference) speaker, summed. [overMerges] and [overSplits] count the reference (hypothesis) speakers that share their
 * majority speaker on the other side with another one: per majority speaker, the number of speakers that have it minus
 * one. Without attributed time, [confusion] is 0 and [purity] and [coverage] are 1.
 */
internal data class DiarizationScore(
    val scoredMs: Long,
    val attributedMs: Long,
    val confusedMs: Long,
    val purityMs: Long,
    val coverageMs: Long,
    val overMerges: Int,
    val overSplits: Int,
) {
    /** [confusedMs] over [scoredMs]. */
    val confusion: Double get() = if (attributedMs == 0L) 0.0 else confusedMs.toDouble() / scoredMs

    /** [purityMs] over [attributedMs]. */
    val purity: Double get() = if (attributedMs == 0L) 1.0 else purityMs.toDouble() / attributedMs

    /** [coverageMs] over [attributedMs]. */
    val coverage: Double get() = if (attributedMs == 0L) 1.0 else coverageMs.toDouble() / attributedMs
}

/**
 * [scores] pooled: their times and counts summed, so each recording weighs by its time. A recording without attributed
 * time is left out entirely, its scored time too, so it weighs nothing.
 */
internal fun aggregateScores(scores: List<DiarizationScore>): DiarizationScore {
    val weighed = scores.filter { it.attributedMs > 0 }
    return DiarizationScore(
        scoredMs = weighed.sumOf { it.scoredMs },
        attributedMs = weighed.sumOf { it.attributedMs },
        confusedMs = weighed.sumOf { it.confusedMs },
        purityMs = weighed.sumOf { it.purityMs },
        coverageMs = weighed.sumOf { it.coverageMs },
        overMerges = weighed.sumOf { it.overMerges },
        overSplits = weighed.sumOf { it.overSplits },
    )
}

/**
 * Scores [hypothesis] against [reference]. Time within [collarMs] of a reference span's start or end is not scored,
 * nor time where the reference has no speaker or more than one. Majority ties go to the first speaker in label order.
 */
internal fun <R : Comparable<R>, H : Comparable<H>> scoreDiarization(
    reference: List<LabelledSpan<R>>,
    hypothesis: List<LabelledSpan<H>>,
    collarMs: Long,
): DiarizationScore {
    val refSpeakers = reference.map { it.speaker }.distinct().sorted()
    val hypSpeakers = hypothesis.map { it.speaker }.distinct().sorted()
    val overlap = Array(refSpeakers.size) { LongArray(hypSpeakers.size) }
    val boundaries = reference.flatMap { listOf(it.startMs, it.endMs) }.distinct()
    val points =
        (
            boundaries.flatMap { listOf(it - collarMs, it + collarMs) } +
                reference.flatMap { listOf(it.startMs, it.endMs) } +
                hypothesis.flatMap { listOf(it.startMs, it.endMs) }
        ).distinct().sorted()
    var scoredMs = 0L
    for (i in 0 until points.size - 1) {
        val from = points[i]
        val to = points[i + 1]
        if (boundaries.any { from >= it - collarMs && to <= it + collarMs }) continue
        val refHere = reference.filter { it.startMs <= from && to <= it.endMs }.map { it.speaker }.distinct()
        if (refHere.size != 1) continue
        scoredMs += to - from
        val hypHere = hypothesis.filter { it.startMs <= from && to <= it.endMs }.map { it.speaker }.distinct()
        if (hypHere.size != 1) continue
        overlap[refSpeakers.indexOf(refHere.single())][hypSpeakers.indexOf(hypHere.single())] += to - from
    }
    val attributedMs = overlap.sumOf { it.sum() }
    return DiarizationScore(
        scoredMs = scoredMs,
        attributedMs = attributedMs,
        confusedMs = attributedMs - maxAssignment(overlap),
        purityMs = hypSpeakers.indices.sumOf { h -> refSpeakers.indices.maxOfOrNull { r -> overlap[r][h] } ?: 0L },
        coverageMs = refSpeakers.indices.sumOf { r -> overlap[r].maxOrNull() ?: 0L },
        overMerges = sharedMajorities(refSpeakers.size, hypSpeakers.size) { r, h -> overlap[r][h] },
        overSplits = sharedMajorities(hypSpeakers.size, refSpeakers.size) { h, r -> overlap[r][h] },
    )
}

/**
 * For each of [count] speakers its majority among [others] speakers (the largest positive [overlap], the first on
 * ties; none without overlap), then per majority speaker the number of speakers that have it, minus one, summed.
 */
private fun sharedMajorities(
    count: Int,
    others: Int,
    overlap: (Int, Int) -> Long,
): Int {
    val majorities =
        (0 until count).mapNotNull { s ->
            (0 until others).filter { overlap(s, it) > 0 }.maxByOrNull { overlap(s, it) }
        }
    return majorities
        .groupingBy { it }
        .eachCount()
        .values
        .sumOf { it - 1 }
}

/**
 * The largest total of [weights] over a one-to-one assignment of rows to columns (a row or column may stay unassigned):
 * the Hungarian algorithm on the square matrix padded with zeros, minimizing `max − weight`.
 */
private fun maxAssignment(weights: Array<LongArray>): Long {
    val n = maxOf(weights.size, weights.firstOrNull()?.size ?: 0)
    if (n == 0) return 0
    val max = weights.maxOf { row -> row.maxOrNull() ?: 0L }

    fun weight(
        r: Int,
        c: Int,
    ): Long = if (r < weights.size && c < weights[r].size) weights[r][c] else 0L

    fun cost(
        r: Int,
        c: Int,
    ): Long = max - weight(r - 1, c - 1)
    // 1-based potentials u (rows), v (columns); rowOf[c] the row assigned to column c (0 = none).
    val u = LongArray(n + 1)
    val v = LongArray(n + 1)
    val rowOf = IntArray(n + 1)
    val way = IntArray(n + 1)
    for (row in 1..n) {
        rowOf[0] = row
        var col0 = 0
        val minv = LongArray(n + 1) { Long.MAX_VALUE }
        val used = BooleanArray(n + 1)
        do {
            used[col0] = true
            val r0 = rowOf[col0]
            var delta = Long.MAX_VALUE
            var col1 = 0
            for (c in 1..n) {
                if (used[c]) continue
                val reduced = cost(r0, c) - u[r0] - v[c]
                if (reduced < minv[c]) {
                    minv[c] = reduced
                    way[c] = col0
                }
                if (minv[c] < delta) {
                    delta = minv[c]
                    col1 = c
                }
            }
            for (c in 0..n) {
                if (used[c]) {
                    u[rowOf[c]] += delta
                    v[c] -= delta
                } else {
                    minv[c] -= delta
                }
            }
            col0 = col1
        } while (rowOf[col0] != 0)
        do {
            val col1 = way[col0]
            rowOf[col0] = rowOf[col1]
            col0 = col1
        } while (col0 != 0)
    }
    return (1..n).sumOf { c -> weight(rowOf[c] - 1, c - 1) }
}
