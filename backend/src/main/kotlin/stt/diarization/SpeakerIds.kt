package stt.diarization

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import stt.db.Segment
import stt.pause.PauseGate
import kotlin.math.sqrt

/**
 * Segments shorter than this, in whole milliseconds, are not clustered (0.5 s, item 09's spec):
 * whisper fragments of that length are mostly silence once padded to the embedding window, so they could fabricate
 * a speaker or take a fixed-count slot.
 */
internal const val SHORT_SEGMENT_MS = 500L

/**
 * The `speakerId` (0-based) of every segment of a task, in segment order (item 09's algorithm, minus the
 * embedding and the file writing). [embeddings] holds one L2-normalized row per segment; [k] = `null` is auto mode.
 *
 * Only segments of at least [SHORT_SEGMENT_MS] are clustered, or all of them when none is that long. The others, and in
 * auto mode those of a cluster with too little speech for a speaker ([MIN_SPEAKER_SPEECH_MS]), start at speakerId 0 and
 * are then rescued to the nearest speaker (see [rescueToNearestSpeaker]). Finally [summary] (by default
 * [logSpeakerSummary]) gets the clustered rows with their final speakerIds; it is diagnostics only, so a failure in it
 * is logged and never fails the labelling. Runs on [Dispatchers.Default]; the
 * clustering checks [gate] and cancellation between merges and reports progress to [onMergeDone] (see [upgmaMerges]).
 */
internal suspend fun speakerIds(
    segments: List<Segment>,
    embeddings: Array<FloatArray>,
    k: Int?,
    maxSpeakers: Int,
    gate: PauseGate? = null,
    summary: (clusteredEmbeddings: Array<FloatArray>, clusteredSpeakerIds: List<Int>) -> Unit = ::logSpeakerSummary,
    onMergeDone: Progress = { _, _ -> },
): List<Int> =
    withContext(Dispatchers.Default) {
        val clustered = segments.indices.filter { segments[it].isLong() }.ifEmpty { segments.indices.toList() }
        val clusteredEmbeddings = Array(clustered.size) { embeddings[clustered[it]] }
        val clusteredSpeechMs = LongArray(clustered.size) { segments[clustered[it]].durationMs }
        val clusteredSpeakerIds = clusterSegments(clusteredEmbeddings, clusteredSpeechMs, k, maxSpeakers, gate, onMergeDone)
        val speakerIdOfRow = arrayOfNulls<Int>(segments.size)
        clustered.forEachIndexed { pos, row -> speakerIdOfRow[row] = clusteredSpeakerIds[pos] }
        val speakerIds = rescueToNearestSpeaker(speakerIdOfRow, embeddings)
        try {
            summary(clusteredEmbeddings, clustered.map { speakerIds[it] })
        } catch (e: Exception) {
            speakerSummaryLogger.warn("speaker summary failed", e)
        }
        speakerIds.asList()
    }

/**
 * [speakerIdOfRow] with every `null` replaced by the speaker whose centroid ([speakerCentroids] of the rows that have
 * one) is nearest to the row's own embedding, any speaker, not only its neighbours in time (item 09
 * rescue): the highest dot product among the non-zero centroids (the first on ties), or 0 without a non-zero centroid.
 */
private fun rescueToNearestSpeaker(
    speakerIdOfRow: Array<Int?>,
    embeddings: Array<FloatArray>,
): IntArray {
    val speakerIds = IntArray(speakerIdOfRow.size) { speakerIdOfRow[it] ?: 0 }
    val (assigned, unassigned) = speakerIds.indices.partition { speakerIdOfRow[it] != null }
    if (unassigned.isEmpty()) return speakerIds
    val centroids = speakerCentroids(assigned, speakerIds, embeddings)
    val nonZero = centroids.indices.filter { c -> centroids[c].any { it != 0.0 } }
    if (nonZero.isEmpty()) return speakerIds
    for (row in unassigned) {
        speakerIds[row] = nonZero.maxBy { c -> dot(embeddings[row], centroids[c]) }
    }
    return speakerIds
}

/**
 * One centroid per speaker `0..max(speakerIds)`: the L2-normalized sum, in double, of the embeddings of the [rows]
 * with that speakerId; zero when there is none or the sum is zero.
 */
private fun speakerCentroids(
    rows: List<Int>,
    speakerIds: IntArray,
    embeddings: Array<FloatArray>,
): Array<DoubleArray> {
    val centroids = Array(speakerIds.max() + 1) { DoubleArray(embeddings[0].size) }
    for (row in rows) {
        val centroid = centroids[speakerIds[row]]
        for (d in centroid.indices) centroid[d] += embeddings[row][d].toDouble()
    }
    for (centroid in centroids) {
        val norm = sqrt(centroid.sumOf { it * it })
        if (norm > 0) for (d in centroid.indices) centroid[d] /= norm
    }
    return centroids
}

private val Segment.durationMs get() = endMs - startMs

/** Whether this segment is at least [SHORT_SEGMENT_MS] long. */
private fun Segment.isLong() = durationMs >= SHORT_SEGMENT_MS
