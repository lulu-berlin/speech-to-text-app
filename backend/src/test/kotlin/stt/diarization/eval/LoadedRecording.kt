package stt.diarization.eval

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import stt.db.Segment
import stt.http.TurnsJson
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

/** One recording's label files, read: the app's [segments], and the [reference] turns they are scored against. */
internal class LoadedRecording(
    val files: LabelledRecording,
    val reference: List<LabelledSpan<String>>,
    val segments: List<Segment>,
)

/**
 * Reads the label files of [files]. The segments are those of its `turns.json`; correcting speakers in the app never
 * changes them. The reference is its `ref.srt` when it has one, otherwise the corrected turns of the `turns.json`.
 */
internal suspend fun loadRecording(files: LabelledRecording): LoadedRecording {
    val turns = parseFile(files.turns, ::parseTurns)
    return LoadedRecording(
        files = files,
        reference = files.reference?.let { parseFile(it, ::parseReference) } ?: turns.reference(),
        segments =
            turns.turns.flatMap { it.segments }.mapIndexed { seq, segment ->
                Segment(chunkIdx = 0, seq = seq, startMs = segment.startMs, endMs = segment.endMs, text = segment.text, speakerId = null)
            },
    )
}

/** [parse] over the text of [file], its failure's message prefixed with the file's name. */
private suspend fun <T> parseFile(
    file: Path,
    parse: (String) -> T,
): T {
    val text = withContext(Dispatchers.IO) { Files.readString(file) }
    try {
        return parse(text)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("${file.name}, ${e.message}", e)
    }
}

/** Another app version may have added fields the harness does not read. */
private val turnsFormat = Json { ignoreUnknownKeys = true }

/** A saved answer of `GET /api/tasks/{id}/turns`; one that is not, or whose task ran with speakers off, fails. */
private fun parseTurns(json: String): TurnsJson {
    val answer = turnsFormat.decodeFromString<TurnsJson>(json)
    val ids = answer.speakers.map { it.speakerId }
    require(answer.turns.isNotEmpty()) { "no turns in it" }
    require(answer.turns.all { it.speakerId in ids }) { "a turn has no speaker; save it from a task transcribed with speakers" }
    return answer
}

private fun TurnsJson.reference(): List<LabelledSpan<String>> {
    val names = speakers.associate { it.speakerId to it.speaker }
    return turns.map { LabelledSpan(names.getValue(it.speakerId!!), it.startMs, it.endMs) }
}
