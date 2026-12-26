package stt.diarization.eval

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import stt.db.Segment

class BaselineReportSpec :
    BehaviorSpec({
        given("a recording with a speaker change inside a segment, and one that merges A with B and splits C in two") {
            `when`("the baseline report is built from their fixed speaker ids") {
                then("there is one row per recording and the pooled aggregate, mixed segments included, all hand-derived") {
                    val change =
                        DiarizedRecording(
                            name = "change",
                            reference = listOf(LabelledSpan("A", 0, 13_000), LabelledSpan("B", 13_000, 20_000)),
                            segments = segments(0L to 12_000L, 12_000L to 20_000L),
                            speakerIds = listOf(0, 1),
                            runtimeMs = 1_200,
                            heldOut = false,
                        )
                    val mergeAndSplit =
                        DiarizedRecording(
                            name = "merge-and-split",
                            reference =
                                listOf(LabelledSpan("A", 0, 4_000), LabelledSpan("B", 4_000, 8_000), LabelledSpan("C", 8_000, 14_000)),
                            segments = segments(0L to 4_000L, 4_000L to 8_000L, 8_000L to 11_000L, 11_000L to 14_000L),
                            speakerIds = listOf(0, 0, 1, 2),
                            runtimeMs = 800,
                            heldOut = true,
                        )

                    val report = baselineReport(listOf(change, mergeAndSplit))

                    report.rows.map { it.name } shouldBe listOf("change", "merge-and-split")
                    report.rows.map { it.heldOut } shouldBe listOf(false, true)
                    report.rows.map { it.runtimeMs } shouldBe listOf(1_200L, 800L)
                    report.aggregate.runtimeMs shouldBe 2_000

                    // Collar 250 ms. Scored A 0.25–12.75 and B 13.25–19.75 s: 12500 + 6500, all attributed. Overlaps:
                    // A×0 = 11750, A×1 = 750 (12–12.75 s), B×1 = 6500; A→0, B→1 leaves A×1 confused.
                    report.rows[0].score shouldBe
                        DiarizationScore(
                            scoredMs = 19_000,
                            attributedMs = 19_000,
                            confusedMs = 750,
                            purityMs = 18_250,
                            coverageMs = 18_250,
                            overMerges = 0,
                            overSplits = 0,
                        )
                    // The second segment, 12–20 s, holds A and B.
                    report.rows[0].mixed shouldBe
                        MixedSegments(segments = 1, totalSegments = 2, ms = 8_000, totalMs = 20_000, extraSpeakers = 1)

                    // Scored A 0.25–3.75, B 4.25–7.75, C 8.25–13.75 s: 3500 + 3500 + 5500. Overlaps: A×0 = B×0 = 3500,
                    // C×1 = C×2 = 2750. The best mapping keeps 3500 + 2750, so 6250 are confused; purity takes 3500 +
                    // 2750 + 2750 and coverage 3500 + 3500 + 2750.
                    report.rows[1].score shouldBe
                        DiarizationScore(
                            scoredMs = 12_500,
                            attributedMs = 12_500,
                            confusedMs = 6_250,
                            purityMs = 9_000,
                            coverageMs = 9_750,
                            overMerges = 1,
                            overSplits = 1,
                        )
                    report.rows[1].mixed shouldBe
                        MixedSegments(segments = 0, totalSegments = 4, ms = 0, totalMs = 14_000, extraSpeakers = 0)

                    // Pooled, not averaged: the mean of the rows' confusions would be 0.27, not 7000 / 31500 = 0.22.
                    report.aggregate.score.confusion shouldBe 7_000.0 / 31_500.0
                    report.aggregate.score.purity shouldBe 27_250.0 / 31_500.0
                    report.aggregate.score.coverage shouldBe 28_000.0 / 31_500.0
                    report.aggregate.score.overMerges shouldBe 1
                    report.aggregate.score.overSplits shouldBe 1
                    report.aggregate.mixed shouldBe
                        MixedSegments(segments = 1, totalSegments = 6, ms = 8_000, totalMs = 34_000, extraSpeakers = 1)
                }
            }
        }
    })

private fun segments(vararg times: Pair<Long, Long>) =
    times.mapIndexed { seq, (startMs, endMs) ->
        Segment(chunkIdx = 0, seq = seq, startMs = startMs, endMs = endMs, text = "s$seq", speakerId = null)
    }
