package stt.diarization.eval

import stt.diarization.MIN_SPEAKER_SHARE
import stt.diarization.MIN_SPEAKER_SPEECH_MS
import stt.diarization.SHORT_SEGMENT_MS
import stt.diarization.SPEAKER_DISTANCE_THRESHOLD
import java.util.Locale

/** What produced a [BaselineReport]; the pipeline's constants are read from the code when it is printed. */
internal data class BaselineConfiguration(
    val commit: String,
    val model: String,
    val modelSha256: String,
    val calibration: Boolean,
)

/**
 * [report] as text: the commit and configuration of its [run], then a Markdown table with one line per recording and
 * the aggregate. Only the aggregate may be committed; recording names stay local (roadmap item 83).
 */
internal fun reportLines(
    report: BaselineReport,
    run: BaselineConfiguration,
): List<String> {
    val header =
        listOf(
            "recording",
            "held out",
            "scored s",
            "attributed s",
            "confusion",
            "purity",
            "coverage",
            "over-merges",
            "over-splits",
            "mixed segments",
            "mixed s",
            "extra speakers",
            "runtime s",
        )
    val aggregate = report.aggregate
    return listOf(
        "commit: ${run.commit}",
        "run: ${if (run.calibration) "calibration, held-out recordings left out" else "all recordings"}",
        "model: ${run.model} (sha256 ${run.modelSha256}), ONNX Runtime's default threads",
        "speakers: auto, at most $MAX_SPEAKERS; distance threshold $SPEAKER_DISTANCE_THRESHOLD; " +
            "at least $MIN_SPEAKER_SPEECH_MS ms or 1/$MIN_SPEAKER_SHARE of the speech; " +
            "segments under $SHORT_SEGMENT_MS ms not clustered",
        "scoring: $COLLAR_MS ms collar; runtime is embedding and clustering, without decoding",
        "",
        tableLine(header),
        tableLine(header.map { "---" }),
    ) +
        report.rows.map { tableLine(listOf(it.name, if (it.heldOut) "yes" else "no") + cells(it.score, it.mixed, it.runtimeMs)) } +
        tableLine(listOf("aggregate", "") + cells(aggregate.score, aggregate.mixed, aggregate.runtimeMs))
}

private fun cells(
    score: DiarizationScore,
    mixed: MixedSegments,
    runtimeMs: Long,
) = listOf(
    seconds(score.scoredMs),
    seconds(score.attributedMs),
    percent(score.confusion),
    percent(score.purity),
    percent(score.coverage),
    score.overMerges.toString(),
    score.overSplits.toString(),
    "${mixed.segments} of ${mixed.totalSegments} (${percent(mixed.segments.toDouble() / mixed.totalSegments)})",
    "${seconds(mixed.ms)} of ${seconds(mixed.totalMs)} (${percent(mixed.ms.toDouble() / mixed.totalMs)})",
    mixed.extraSpeakers.toString(),
    seconds(runtimeMs),
)

private fun tableLine(cells: List<String>) = cells.joinToString(" | ", prefix = "| ", postfix = " |")

private fun seconds(ms: Long) = String.format(Locale.ROOT, "%.3f", ms / 1000.0)

private fun percent(share: Double) = String.format(Locale.ROOT, "%.2f%%", share * 100)
