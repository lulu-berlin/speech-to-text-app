package stt.diarization.eval

import stt.db.Segment

/**
 * One labelled recording after diarization: [speakerIds] holds the speaker of each of [segments], in their order, and
 * [runtimeMs] how long the diarization took.
 */
internal data class DiarizedRecording(
    val name: String,
    val reference: List<LabelledSpan<String>>,
    val segments: List<Segment>,
    val speakerIds: List<Int>,
    val runtimeMs: Long,
    val heldOut: Boolean,
)

/** One recording's line of the [BaselineReport]. */
internal data class ReportRow(
    val name: String,
    val heldOut: Boolean,
    val runtimeMs: Long,
    val score: DiarizationScore,
    val mixed: MixedSegments,
)

/** All rows of a [BaselineReport] pooled ([aggregateScores], [aggregateMixedSegments]), the runtimes summed. */
internal data class ReportAggregate(
    val runtimeMs: Long,
    val score: DiarizationScore,
    val mixed: MixedSegments,
)

internal data class BaselineReport(
    val rows: List<ReportRow>,
    val aggregate: ReportAggregate,
)

/** The collar of roadmap item 83's metric definitions (NIST md-eval's). */
internal const val COLLAR_MS = 250L

/** Scores every one of [recordings] against its reference: one row each, in their order, and the pooled aggregate. */
internal fun baselineReport(recordings: List<DiarizedRecording>): BaselineReport {
    val rows =
        recordings.map { recording ->
            val hypothesis =
                recording.segments.zip(recording.speakerIds) { segment, id -> LabelledSpan(id, segment.startMs, segment.endMs) }
            ReportRow(
                name = recording.name,
                heldOut = recording.heldOut,
                runtimeMs = recording.runtimeMs,
                score = scoreDiarization(recording.reference, hypothesis, COLLAR_MS),
                mixed = mixedSegments(recording.segments, recording.reference),
            )
        }
    return BaselineReport(
        rows = rows,
        aggregate =
            ReportAggregate(
                runtimeMs = rows.sumOf { it.runtimeMs },
                score = aggregateScores(rows.map { it.score }),
                mixed = aggregateMixedSegments(rows.map { it.mixed }),
            ),
    )
}
