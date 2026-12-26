package stt.diarization.eval

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import stt.audio.AudioDecoder
import stt.audio.encodeCanonical
import stt.diarization.Embeddings
import stt.diarization.PcmSource
import stt.diarization.SpeakerModel
import stt.diarization.speakerIds
import stt.process.ProcessRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.measureTimedValue

/** The upload's default number of speakers at most, which the labelled set was transcribed with. */
internal const val MAX_SPEAKERS = 8

/**
 * Diarizes the recordings of [labels] ([labelledRecordings]) as the app does with speakers on auto, over the segments
 * the app stored, and scores them. The runtime is the embedding's and the clustering's; decoding and loading the model
 * are not in it. Every label file is read first, so a malformed one fails, naming the file, before the long run.
 */
internal suspend fun runBaseline(
    labels: Path,
    modelPath: Path,
    calibration: Boolean,
): BaselineReport {
    val recordings = labelledRecordings(labels, calibration).map { loadRecording(it) }
    require(recordings.isNotEmpty()) { "no recording to score in $labels" }
    return SpeakerModel.load(modelPath).use { model ->
        val embeddings = Embeddings(model)
        baselineReport(recordings.map { diarize(it, embeddings) })
    }
}

private suspend fun diarize(
    recording: LoadedRecording,
    embeddings: Embeddings,
): DiarizedRecording {
    val segments = recording.segments
    val pcm = decode(recording.files.audio)
    val (speakerIds, runtime) =
        measureTimedValue { speakerIds(segments, embeddings.embed(pcm, segments), k = null, maxSpeakers = MAX_SPEAKERS) }
    return DiarizedRecording(
        name = recording.files.name,
        reference = recording.reference,
        segments = segments,
        speakerIds = speakerIds,
        runtimeMs = runtime.inWholeMilliseconds,
        heldOut = recording.files.heldOut,
    )
}

/**
 * [audio] as the app's diarization hears it: encoded to the canonical clip, then decoded. Both files lie in a directory
 * beside [audio] until they are read, because recordings must not leave the labelled set's directory.
 */
private suspend fun decode(audio: Path): PcmSource {
    val scratch = withContext(Dispatchers.IO) { Files.createTempDirectory(audio.parent, ".decode") }
    try {
        val canonical = scratch.resolve("canonical.flac")
        val pcm = scratch.resolve("canonical.f32")
        val runner = ProcessRunner()
        encodeCanonical(runner, audio, canonical)
        AudioDecoder(runner).decode(canonical, pcm)
        val bytes = withContext(Dispatchers.IO) { Files.readAllBytes(pcm) }
        val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return object : PcmSource {
            override val totalSamples = floats.capacity()

            override suspend fun samples(
                fromSample: Int,
                toSample: Int,
            ) = FloatArray(toSample - fromSample).also { floats.get(fromSample, it) }
        }
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { scratch.toFile().deleteRecursively() }
    }
}
