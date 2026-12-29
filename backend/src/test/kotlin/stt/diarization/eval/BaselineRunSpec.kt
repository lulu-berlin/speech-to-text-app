package stt.diarization.eval

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Files
import java.nio.file.Path

/** What fails before anything is decoded or the model is loaded: the model path of these runs does not exist. */
class BaselineRunSpec :
    BehaviorSpec({
        val noModel = Path.of("no-such-model.onnx")

        given("a recording with a malformed ref.srt, or a turns.json that is broken or has no speakers") {
            `when`("the baseline runs") {
                then("it fails naming the file, and the line of a ref.srt") {
                    val turns = turnsJson(listOf("Ann"), Turn(0, 0L to 2_000L))
                    val cue = "1\n00:00:00,000 --> 00:00:01,000\nAnn: One.\n\n"
                    val noSpeakers = "talk.turns.json, a turn has no speaker"
                    val cases =
                        listOf(
                            Triple(turns, "$cue\n2\n00:00:01,000 -> 00:00:02,000\nBob: Two.\n", "talk.ref.srt, line 7: "),
                            Triple(turnsJson(emptyList(), Turn(null, 0L to 2_000L)), null, noSpeakers),
                            Triple(turnsJson(emptyList(), Turn(null, 0L to 2_000L)), cue, noSpeakers),
                            Triple(turns.dropLast(5), null, "talk.turns.json, "),
                            Triple("""{"error": "not-completed"}""", null, "talk.turns.json, "),
                        )
                    for ((turnsText, srt, message) in cases) {
                        val labels = tempdir().toPath()
                        Files.createFile(labels.resolve("talk.wav"))
                        Files.writeString(labels.resolve("talk.turns.json"), turnsText)
                        if (srt != null) Files.writeString(labels.resolve("talk.ref.srt"), srt)

                        shouldThrow<IllegalArgumentException> { runBaseline(labels, noModel, calibration = false) }
                            .message shouldStartWith message
                    }
                }
            }
        }

        given("a labels directory without a recording") {
            `when`("the baseline runs") {
                then("it fails instead of reporting perfect scores over nothing") {
                    val labels = tempdir().toPath()

                    shouldThrow<IllegalArgumentException> { runBaseline(labels, noModel, calibration = false) }
                        .message shouldBe "no recording to score in $labels"
                }
            }
        }
    })
