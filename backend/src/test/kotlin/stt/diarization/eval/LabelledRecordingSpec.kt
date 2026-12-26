package stt.diarization.eval

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path

class LabelledRecordingSpec :
    BehaviorSpec({
        given("a labels directory with two complete recordings, one of them listed in held-out.txt") {
            val labels = tempdir().toPath()
            labels.touch("talk.MP3", "talk.turns.json", "talk.ref.srt")
            labels.touch("a.panel.wav", "a.panel.turns.json")
            Files.write(labels.resolve("held-out.txt"), listOf("talk", ""))
            val panel =
                LabelledRecording(
                    name = "a.panel",
                    audio = labels.resolve("a.panel.wav"),
                    turns = labels.resolve("a.panel.turns.json"),
                    reference = null,
                    heldOut = false,
                )
            val talk =
                LabelledRecording(
                    name = "talk",
                    audio = labels.resolve("talk.MP3"),
                    turns = labels.resolve("talk.turns.json"),
                    reference = labels.resolve("talk.ref.srt"),
                    heldOut = true,
                )

            `when`("the set is listed for a scoring run") {
                then("it holds both, by name, the held-out one marked") {
                    labelledRecordings(labels, calibration = false) shouldBe listOf(panel, talk)
                }
            }

            `when`("the set is listed for a calibration run") {
                then("the held-out recording is left out") {
                    labelledRecordings(labels, calibration = true) shouldBe listOf(panel)
                }
            }
        }

        given("recordings that each lack their audio or their turns") {
            `when`("the set is listed") {
                then("it fails naming the missing file, also when the recording is held out") {
                    val present = listOf(listOf("talk.turns.json"), listOf("talk.wav"), listOf("talk.wav", "talk.ref.srt"))
                    val expected = listOf("talk.<audio>", "talk.turns.json", "talk.turns.json")
                    for (missing in present.indices) {
                        val labels = tempdir().toPath()
                        labels.touch(*present[missing].toTypedArray())
                        Files.write(labels.resolve("held-out.txt"), listOf("talk"))

                        for (calibration in listOf(false, true)) {
                            shouldThrow<IllegalArgumentException> { labelledRecordings(labels, calibration) }
                                .message shouldBe "missing in $labels: ${expected[missing]}"
                        }
                    }
                }
            }
        }

        given("a recording with two audio files") {
            `when`("the set is listed") {
                then("it fails naming both instead of scoring one of them") {
                    val labels = tempdir().toPath()
                    labels.touch("talk.wav", "talk.mp3", "talk.turns.json")

                    shouldThrow<IllegalArgumentException> { labelledRecordings(labels, calibration = false) }
                        .message shouldBe "more than one audio file for a recording in $labels: talk.mp3, talk.wav"
                }
            }
        }

        given("a held-out list that names no recording of the set, and a set without the list") {
            `when`("the set is listed") {
                then("the unknown name fails, and a calibration run fails without the list, so no held-out recording slips in") {
                    val typo = tempdir().toPath()
                    typo.touch("talk.wav", "talk.turns.json")
                    Files.write(typo.resolve("held-out.txt"), listOf("tlak"))
                    shouldThrow<IllegalArgumentException> { labelledRecordings(typo, calibration = false) }.message shouldContain "tlak"

                    val unlisted = tempdir().toPath()
                    unlisted.touch("talk.wav", "talk.turns.json")
                    labelledRecordings(unlisted, calibration = false).map { it.heldOut } shouldBe listOf(false)
                    shouldThrow<IllegalArgumentException> { labelledRecordings(unlisted, calibration = true) }
                        .message shouldContain "held-out.txt"
                }
            }
        }
    })

private fun Path.touch(vararg names: String) = names.forEach { Files.createFile(resolve(it)) }
