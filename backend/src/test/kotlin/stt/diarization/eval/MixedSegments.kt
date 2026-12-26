package stt.diarization.eval

import stt.db.Segment

/** How many whisper segments a reference speaker change falls inside (roadmap item 83's baseline). */
internal data class MixedSegments(
    val segments: Int,
    val totalSegments: Int,
    val ms: Long,
    val totalMs: Long,
    val extraSpeakers: Int,
)

/** Counts the [segments] that two or more reference speakers overlap; such a segment counts whole. */
internal fun mixedSegments(
    segments: List<Segment>,
    reference: List<LabelledSpan<String>>,
): MixedSegments {
    val spans =
        segments.map { segment ->
            reference.filter { it.startMs < segment.endMs && segment.startMs < it.endMs }.map { it.speaker }.distinct()
        }
    val durations = segments.map { it.endMs - it.startMs }
    val mixed = spans.indices.filter { spans[it].size > 1 }
    return MixedSegments(
        segments = mixed.size,
        totalSegments = segments.size,
        ms = mixed.sumOf { durations[it] },
        totalMs = durations.sum(),
        extraSpeakers = mixed.sumOf { spans[it].size - 1 },
    )
}

/** [counts] pooled over recordings: every count and duration summed. */
internal fun aggregateMixedSegments(counts: List<MixedSegments>): MixedSegments =
    MixedSegments(
        segments = counts.sumOf { it.segments },
        totalSegments = counts.sumOf { it.totalSegments },
        ms = counts.sumOf { it.ms },
        totalMs = counts.sumOf { it.totalMs },
        extraSpeakers = counts.sumOf { it.extraSpeakers },
    )
