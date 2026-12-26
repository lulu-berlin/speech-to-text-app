package stt.diarization.eval

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import stt.db.Segment

class MixedSegmentsSpec :
    BehaviorSpec({
        given("whisper segments 0–12 s and 12–20 s over reference speakers A 0–13 s and B 13–20 s") {
            `when`("the segments are counted against the reference") {
                then("the second segment is the one spanning two reference speakers, counted with its whole duration") {
                    val segments =
                        listOf(
                            segment(seq = 0, startMs = 0, endMs = 12_000),
                            segment(seq = 1, startMs = 12_000, endMs = 20_000),
                        )
                    val reference =
                        listOf(
                            LabelledSpan("A", startMs = 0, endMs = 13_000),
                            LabelledSpan("B", startMs = 13_000, endMs = 20_000),
                        )

                    val share = mixedSegments(segments, reference)

                    // Segment 0 lies inside A; segment 1 has A 1000 ms and B 7000 ms overlapping it.
                    share.segments shouldBe 1
                    share.totalSegments shouldBe 2
                    share.ms shouldBe 8_000
                    share.totalMs shouldBe 20_000
                    share.extraSpeakers shouldBe 1
                }
            }
        }
    })

private fun segment(
    seq: Int,
    startMs: Long,
    endMs: Long,
) = Segment(chunkIdx = 0, seq = seq, startMs = startMs, endMs = endMs, text = "s$seq", speakerId = null, originalText = "s$seq")
