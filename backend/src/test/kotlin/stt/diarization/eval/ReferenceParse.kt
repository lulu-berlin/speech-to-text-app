package stt.diarization.eval

private const val ARROW = "-->"
private val CUE_TIMES = Regex("""(\d+):(\d\d):(\d\d),(\d{3}) --> (\d+):(\d\d):(\d\d),(\d{3})""")

/**
 * The turns of a `ref.srt`, the app's SRT download with its cues corrected or split by hand: one turn per cue, its
 * speaker the text before the first colon. Cues may overlap, and their numbers are not read. A malformed cue fails, as
 * `line N: …` with N the 1-based line in the file, and so does a file without cues.
 */
internal fun parseReference(srt: String): List<LabelledSpan<String>> {
    val lines = srt.lines().map { it.trim() }
    val starts = lines.indices.filter { lines[it].isNotEmpty() && (it == 0 || lines[it - 1].isEmpty()) }
    require(starts.isNotEmpty()) { "no cue in it" }
    return starts.map { start -> parseCue(lines.drop(start).takeWhile { it.isNotEmpty() }, start + 1) }
}

/** The turn of the cue [block], whose first line is the file's line [lineNumber]. */
private fun parseCue(
    block: List<String>,
    lineNumber: Int,
): LabelledSpan<String> {
    require(block.size >= 3 && ARROW !in block[0]) {
        "line $lineNumber: expected a cue of three lines, its number, `start --> end` and `speaker: text`"
    }
    val second = block.withIndex().drop(2).firstOrNull { ARROW in it.value }
    require(second == null) { "line ${lineNumber + second!!.index}: a blank line is missing before this cue" }
    val times =
        requireNotNull(CUE_TIMES.matchEntire(block[1])) {
            "line ${lineNumber + 1}: expected times like `00:00:08,300 --> 00:00:14,000`, got `${block[1]}`"
        }.groupValues.drop(1)
    val startMs = cueTime(times.take(4))
    val endMs = cueTime(times.drop(4))
    require(endMs > startMs) { "line ${lineNumber + 1}: end is not after start in `${block[1]}`" }
    val speaker = block[2].substringBefore(':', missingDelimiterValue = "").trim()
    require(speaker.isNotEmpty()) { "line ${lineNumber + 2}: expected `speaker: text`, got `${block[2]}`" }
    return LabelledSpan(speaker, startMs, endMs)
}

/** Hours, minutes, seconds and milliseconds as milliseconds. */
private fun cueTime(fields: List<String>): Long {
    val (hours, minutes, seconds, ms) = fields.map { it.toLong() }
    return ((hours * 60 + minutes) * 60 + seconds) * 1_000 + ms
}
