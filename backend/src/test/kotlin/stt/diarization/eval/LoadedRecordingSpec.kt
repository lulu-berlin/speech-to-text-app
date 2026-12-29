package stt.diarization.eval

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.nio.file.Files

class LoadedRecordingSpec :
    BehaviorSpec({
        given("a corrected recording saved as turns.json, and one with a ref.srt too because a speaker changes inside a segment") {
            `when`("both are loaded and scored with fixed speaker ids") {
                then("the first is scored against the speakers of its turns.json, the second against its ref.srt") {
                    val labels = tempdir().toPath()
                    // The app can only give the segment 12–20 s one speaker; B starts at 13 s, which only the ref.srt says.
                    Files.createFile(labels.resolve("change.wav"))
                    Files.writeString(
                        labels.resolve("change.turns.json"),
                        turnsJson(listOf("Ann Lee", "Bob"), Turn(0, 0L to 12_000L), Turn(1, 12_000L to 20_000L)),
                    )
                    Files.writeString(
                        labels.resolve("change.ref.srt"),
                        """
                        1
                        00:00:00,000 --> 00:00:13,000
                        Ann Lee: Well: one.

                        2
                        00:00:13,000 --> 00:00:20,000
                        Bob: Two.

                        """.trimIndent(),
                    )
                    Files.createFile(labels.resolve("merge-and-split.wav"))
                    Files.writeString(
                        labels.resolve("merge-and-split.turns.json"),
                        turnsJson(
                            listOf("Ann Lee", "Bob", "Cy"),
                            Turn(0, 0L to 4_000L),
                            Turn(1, 4_000L to 8_000L),
                            Turn(2, 8_000L to 11_000L, 11_000L to 14_000L),
                        ),
                    )

                    val speakerIds = mapOf("change" to listOf(0, 1), "merge-and-split" to listOf(0, 0, 1, 2))
                    val report =
                        baselineReport(
                            labelledRecordings(labels, calibration = false).map { files ->
                                val loaded = loadRecording(files)
                                DiarizedRecording(
                                    name = files.name,
                                    reference = loaded.reference,
                                    segments = loaded.segments,
                                    speakerIds = speakerIds.getValue(files.name),
                                    runtimeMs = 0,
                                    heldOut = files.heldOut,
                                )
                            },
                        )

                    // The numbers BaselineReportSpec derives by hand for the same two recordings.
                    report.rows[0].score shouldBe
                        DiarizationScore(
                            19_000,
                            19_000,
                            confusedMs = 750,
                            purityMs = 18_250,
                            coverageMs = 18_250,
                            overMerges = 0,
                            overSplits = 0,
                        )
                    report.rows[0].mixed shouldBe MixedSegments(1, 2, ms = 8_000, totalMs = 20_000, extraSpeakers = 1)
                    report.rows[1].score shouldBe
                        DiarizationScore(
                            12_500,
                            12_500,
                            confusedMs = 6_250,
                            purityMs = 9_000,
                            coverageMs = 9_750,
                            overMerges = 1,
                            overSplits = 1,
                        )
                    report.rows[1].mixed shouldBe MixedSegments(0, 4, ms = 0, totalMs = 14_000, extraSpeakers = 0)
                }
            }
        }
    })

/** One turn of [speakerId] over consecutive [segments], each its start and end in milliseconds. */
internal class Turn(
    val speakerId: Int?,
    vararg val segments: Pair<Long, Long>,
)

/** What `GET /api/tasks/{id}/turns` answers for [speakers] (ids in list order) and [turns], in the form of `docs/api/turns.json`. */
internal fun turnsJson(
    speakers: List<String>,
    vararg turns: Turn,
): String {
    val speakerList = speakers.withIndex().joinToString { (id, name) -> """{"speakerId": $id, "speaker": "$name"}""" }
    val turnList =
        turns.joinToString { turn ->
            val segments =
                turn.segments.joinToString { (startMs, endMs) ->
                    """{"id": 1, "startMs": $startMs, "endMs": $endMs, "text": "words", "edited": false}"""
                }
            """{"speakerId": ${turn.speakerId}, "startMs": ${turn.segments.first().first}, """ +
                """"endMs": ${turn.segments.last().second}, "text": "words", "segments": [$segments]}"""
        }
    return """{"hasMerges": false, "speakers": [$speakerList], "turns": [$turnList]}"""
}
