package stt.diarization.eval

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import stt.http.ALLOWED_EXTENSIONS
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

/**
 * The files of one recording of the labelled set: its [audio], the corrected [turns] saved from the app and, when a
 * speaker changes inside a segment, the hand-split [reference]. [heldOut]: never calibrated, adapted or fine-tuned on.
 */
internal data class LabelledRecording(
    val name: String,
    val audio: Path,
    val turns: Path,
    val reference: Path?,
    val heldOut: Boolean,
)

private const val TURNS_SUFFIX = ".turns.json"
private const val REFERENCE_SUFFIX = ".ref.srt"
private const val HELD_OUT_LIST = "held-out.txt"

/**
 * The recordings in the [labels] directory, by name: `<name>.<audio>` in any format the app accepts, `<name>.turns.json`
 * and optionally `<name>.ref.srt`. A recording without its audio or its turns fails, naming the missing files, and so
 * does one with several audio files. `held-out.txt` lists the held-out recordings, one name per line, and may only name
 * recordings of the set. A [calibration] run leaves them out and needs the list to exist, so it cannot use a held-out
 * recording unnoticed.
 */
internal suspend fun labelledRecordings(
    labels: Path,
    calibration: Boolean,
): List<LabelledRecording> =
    withContext(Dispatchers.IO) {
        val files = labels.listDirectoryEntries()
        val audioFiles = files.filter { it.extension.lowercase() in ALLOWED_EXTENSIONS }.groupBy { it.nameWithoutExtension }
        val ambiguous = audioFiles.values.filter { it.size > 1 }.flatten()
        require(ambiguous.isEmpty()) {
            "more than one audio file for a recording in $labels: ${ambiguous.map { it.name }.sorted().joinToString()}"
        }
        val audio = audioFiles.mapValues { it.value.single() }
        val turns = files.withSuffix(TURNS_SUFFIX)
        val references = files.withSuffix(REFERENCE_SUFFIX)
        val names = (audio.keys + turns.keys + references.keys).sorted()
        val missing =
            names.flatMap { name ->
                listOfNotNull(
                    "$name.<audio>".takeIf { name !in audio },
                    "$name$TURNS_SUFFIX".takeIf { name !in turns },
                )
            }
        require(missing.isEmpty()) { "missing in $labels: ${missing.joinToString()}" }

        val list = labels.resolve(HELD_OUT_LIST)
        require(!calibration || list.exists()) { "a calibration run needs $list" }
        val heldOut = if (list.exists()) Files.readAllLines(list).map { it.trim() }.filter { it.isNotEmpty() } else emptyList()
        val unknown = heldOut - names.toSet()
        require(unknown.isEmpty()) { "$list names no recording of the set: ${unknown.joinToString()}" }

        names
            .map { LabelledRecording(it, audio.getValue(it), turns.getValue(it), references[it], heldOut = it in heldOut) }
            .filterNot { calibration && it.heldOut }
    }

private fun List<Path>.withSuffix(suffix: String): Map<String, Path> =
    filter { it.name.endsWith(suffix) }.associateBy { it.name.removeSuffix(suffix) }
