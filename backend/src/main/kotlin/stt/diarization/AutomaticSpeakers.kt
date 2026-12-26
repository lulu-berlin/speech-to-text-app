package stt.diarization

/**
 * Cosine distance from which on two clusters are two speakers in auto mode: 0.5448, measured for CAM++ on 18 LibriSpeech
 * clips of 6 readers as the value with the fewest misclassified pairs (ADR 0032).
 */
internal const val SPEAKER_DISTANCE_THRESHOLD = 0.5448

/**
 * Speech a cluster needs to be a speaker in auto mode: 6 s, but in a short recording no more than a
 * [MIN_SPEAKER_SHARE]th of its speech. Smaller clusters are mostly odd segments of the other speakers.
 */
internal const val MIN_SPEAKER_SPEECH_MS = 6_000L

/** See [MIN_SPEAKER_SPEECH_MS]: a tenth. */
internal const val MIN_SPEAKER_SHARE = 10

/**
 * Labels in auto mode: the speakers are the clusters that are left when only the merges below
 * [SPEAKER_DISTANCE_THRESHOLD] are applied and that have enough speech ([rowsWithEnoughSpeech]), numbered in order of
 * first appearance; the rows of the other clusters get `null`. While that is more than [maxSpeakers] speakers, the next
 * closest clusters are merged. A merged cluster is a speaker only when it holds one from before these merges, so clusters
 * with too little speech take no speaker's place, not even together.
 */
internal fun automaticLabels(
    merges: List<Merge>,
    speechMs: LongArray,
    maxSpeakers: Int,
): List<Int?> {
    var applied = merges.count { it.height < SPEAKER_DISTANCE_THRESHOLD }
    var clusterOfRow = cutLabels(speechMs.size, merges.take(applied))
    val speakerRows = rowsWithEnoughSpeech(clusterOfRow, speechMs)
    while (true) {
        val speakers = speakerRows.map { clusterOfRow[it] }.distinct().sorted()
        if (speakers.size <= maxSpeakers) {
            return clusterOfRow.map { cluster -> speakers.indexOf(cluster).takeIf { it >= 0 } }
        }
        applied++
        clusterOfRow = cutLabels(speechMs.size, merges.take(applied))
    }
}

/**
 * The rows of the clusters of [clusterOfRow] with at least [MIN_SPEAKER_SPEECH_MS] of the rows' [speechMs], or a
 * [MIN_SPEAKER_SHARE]th of all of it when that is less; every row when no cluster has that much.
 */
private fun rowsWithEnoughSpeech(
    clusterOfRow: List<Int>,
    speechMs: LongArray,
): List<Int> {
    val clusterSpeechMs = LongArray(clusterOfRow.max() + 1)
    clusterOfRow.forEachIndexed { row, cluster -> clusterSpeechMs[cluster] += speechMs[row] }
    val minSpeechMs = minOf(MIN_SPEAKER_SPEECH_MS, speechMs.sum() / MIN_SPEAKER_SHARE)
    return clusterOfRow.indices.filter { clusterSpeechMs[clusterOfRow[it]] >= minSpeechMs }.ifEmpty { clusterOfRow.indices.toList() }
}
