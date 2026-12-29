package stt.diarization.eval

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

class ReferenceParseSpec :
    BehaviorSpec({
        given("a hand-split ref.srt: names with spaces, a text with a colon, two cues at once, Windows line ends and extra blank lines") {
            `when`("it is parsed") {
                then("every cue is one turn: its times, and the speaker before the first colon") {
                    val srt =
                        """

                        1
                        00:00:12,000 --> 00:00:17,300
                        Ann Lee: Two things: one,


                        2
                        00:00:17,300 --> 01:00:20,000
                        Speaker 4: two

                        2b
                        00:00:19,000 --> 00:00:19,500
                        Bob:
                        """.trimIndent().replace("\n", "\r\n")

                    parseReference(srt) shouldBe
                        listOf(
                            LabelledSpan("Ann Lee", startMs = 12_000, endMs = 17_300),
                            LabelledSpan("Speaker 4", startMs = 17_300, endMs = 3_620_000),
                            LabelledSpan("Bob", startMs = 19_000, endMs = 19_500),
                        )
                }
            }
        }

        given("ref.srt files with one malformed block each") {
            `when`("they are parsed") {
                then("parsing fails naming the malformed line's number in the file") {
                    val cue = "1\n00:00:00,000 --> 00:00:01,000\nAnn: One.\n\n"
                    val files =
                        mapOf(
                            // Times that are not a cue's, an end not after its start, no speaker, no text, no number line.
                            "${cue}2\n00:00:01.000 --> 00:00:02.000\nBob: Two.\n" to "line 6: expected",
                            "${cue}2\n00:00:02,000 --> 00:00:02,000\nBob: Two.\n" to "line 6: end is not after start",
                            "${cue}2\n00:00:01,000 --> 00:00:02,000\nTwo.\n" to "line 7: expected",
                            "${cue}2\n00:00:01,000 --> 00:00:02,000\n: Two.\n" to "line 7: expected",
                            "${cue}2\n00:00:01,000 --> 00:00:02,000\n" to "line 5: expected",
                            "${cue}00:00:01,000 --> 00:00:02,000\nBob: Two.\n" to "line 5: expected",
                            // The blank line between two blocks is missing, so the second would go unnoticed.
                            "${cue.trimEnd()}\n2\n00:00:01,000 --> 00:00:02,000\nBob: Two.\n" to "line 5: a blank line is missing",
                            "" to "no cue in it",
                        )
                    for ((srt, message) in files) {
                        shouldThrow<IllegalArgumentException> { parseReference(srt) }.message shouldStartWith message
                    }
                }
            }
        }
    })
