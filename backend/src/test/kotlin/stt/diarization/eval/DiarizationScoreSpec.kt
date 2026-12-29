package stt.diarization.eval

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class DiarizationScoreSpec :
    BehaviorSpec({
        given("reference speakers A, B, C, A and a hypothesis that merges A with B, splits C in two and misses 0.5 s of A") {
            `when`("the hypothesis is scored against the reference with a 250 ms collar") {
                then("confusion, purity, coverage and the over-merge and over-split counts are the hand-derived ones") {
                    val reference =
                        listOf(
                            LabelledSpan("A", startMs = 0, endMs = 10_000),
                            LabelledSpan("B", startMs = 10_000, endMs = 20_000),
                            LabelledSpan("C", startMs = 20_000, endMs = 30_000),
                            LabelledSpan("A", startMs = 30_000, endMs = 34_000),
                        )
                    val hypothesis =
                        listOf(
                            LabelledSpan(0, startMs = 0, endMs = 9_000),
                            LabelledSpan(0, startMs = 9_000, endMs = 20_000),
                            LabelledSpan(1, startMs = 20_000, endMs = 25_000),
                            LabelledSpan(2, startMs = 25_000, endMs = 30_000),
                            LabelledSpan(0, startMs = 30_500, endMs = 34_000),
                        )

                    val score = scoreDiarization(reference, hypothesis, collarMs = 250)

                    // Reference boundaries 0, 10, 20, 30, 34 s; ±250 ms around each is not scored, so the scored
                    // time is A 0.25–9.75, B 10.25–19.75, C 20.25–29.75, A 30.25–33.75 s: 9500 + 9500 + 9500 + 3500.
                    score.scoredMs shouldBe 32_000
                    // Exactly one hypothesis speaker everywhere in it except A 30.25–30.5 s (250 ms missed).
                    score.attributedMs shouldBe 31_750
                    // Overlaps: A×0 = 9500 + 3250 = 12750, B×0 = 9500, C×1 = 4750, C×2 = 4750. The best one-to-one
                    // mapping is A→0 plus C→1 (or C→2), 17500 ms correct, so 31750 − 17500 = 14250 ms confused.
                    score.confusion shouldBe 14_250.0 / 32_000.0
                    // Per hypothesis speaker its largest reference overlap: 12750 + 4750 + 4750 = 22250.
                    score.purity shouldBe 22_250.0 / 31_750.0
                    // Per reference speaker its largest hypothesis overlap: 12750 + 9500 + 4750 = 27000.
                    score.coverage shouldBe 27_000.0 / 31_750.0
                    // A and B both have 0 as their majority hypothesis speaker (C has 1, the first on its tie).
                    score.overMerges shouldBe 1
                    // 1 and 2 both have C as their majority reference speaker (0 has A: 12750 > 9500).
                    score.overSplits shouldBe 1
                }
            }
        }

        given("reference speakers A and B talking at once for 4 s, and a hypothesis with one speaker throughout") {
            `when`("the hypothesis is scored with a 250 ms collar") {
                then("the overlapped reference time is not scored") {
                    val reference =
                        listOf(
                            LabelledSpan("A", startMs = 0, endMs = 10_000),
                            LabelledSpan("B", startMs = 6_000, endMs = 14_000),
                        )
                    val hypothesis = listOf(LabelledSpan(0, startMs = 0, endMs = 14_000))

                    val score = scoreDiarization(reference, hypothesis, collarMs = 250)

                    // A alone 0–6 s, both 6–10 s, B alone 10–14 s; collars around 0, 6, 10, 14 s. Scored: A 0.25–5.75
                    // and B 10.25–13.75 s, 5500 + 3500; the 4 s of overlap (and their collars) count nowhere.
                    score.scoredMs shouldBe 9_000
                    score.attributedMs shouldBe 9_000
                    // A×0 = 5500, B×0 = 3500; the mapping keeps A→0, so B's 3500 ms are confused.
                    score.confusion shouldBe 3_500.0 / 9_000.0
                    score.purity shouldBe 5_500.0 / 9_000.0
                    score.coverage shouldBe 9_000.0 / 9_000.0
                    score.overMerges shouldBe 1
                    score.overSplits shouldBe 0
                }
            }
        }

        given("a recording whose hypothesis speaks only outside the reference speech, and a recording that merges A with B") {
            `when`("both are scored with a 250 ms collar and aggregated") {
                then("the first scores confusion 0, purity 1 and coverage 1 and leaves the aggregate as the second alone") {
                    val silent =
                        scoreDiarization(
                            listOf(LabelledSpan("A", startMs = 0, endMs = 5_000)),
                            listOf(LabelledSpan(0, startMs = 6_000, endMs = 8_000)),
                            collarMs = 250,
                        )
                    val merged =
                        scoreDiarization(
                            listOf(LabelledSpan("A", startMs = 0, endMs = 4_000), LabelledSpan("B", startMs = 4_000, endMs = 8_000)),
                            listOf(LabelledSpan(0, startMs = 0, endMs = 8_000)),
                            collarMs = 250,
                        )

                    // Scored A 0.25–4.75 s; the hypothesis never speaks there.
                    silent.scoredMs shouldBe 4_500
                    silent.attributedMs shouldBe 0
                    silent.confusion shouldBe 0.0
                    silent.purity shouldBe 1.0
                    silent.coverage shouldBe 1.0
                    silent.overMerges shouldBe 0
                    silent.overSplits shouldBe 0

                    // The second alone: scored A 0.25–3.75 and B 4.25–7.75 s, all under 0; A→0 maps 3500 of 7000 ms.
                    // Pooling the silent recording's 4500 scored ms would give confusion 3500 / 11500 instead.
                    val aggregate = aggregateScores(listOf(silent, merged))
                    aggregate.scoredMs shouldBe 7_000
                    aggregate.attributedMs shouldBe 7_000
                    aggregate.confusion shouldBe 3_500.0 / 7_000.0
                    aggregate.purity shouldBe 3_500.0 / 7_000.0
                    aggregate.coverage shouldBe 7_000.0 / 7_000.0
                    aggregate.overMerges shouldBe 1
                    aggregate.overSplits shouldBe 0
                }
            }
        }

        given("a reference speaker the hypothesis never covers and a hypothesis speaker outside the reference speech") {
            `when`("the recording is scored with a 250 ms collar") {
                then("neither speaker has a majority speaker and neither count is raised") {
                    val reference =
                        listOf(
                            LabelledSpan("A", startMs = 0, endMs = 4_000),
                            LabelledSpan("B", startMs = 4_000, endMs = 8_000),
                        )
                    val hypothesis =
                        listOf(
                            LabelledSpan(0, startMs = 0, endMs = 4_000),
                            LabelledSpan(1, startMs = 9_000, endMs = 10_000),
                        )

                    val score = scoreDiarization(reference, hypothesis, collarMs = 250)

                    // Scored A 0.25–3.75 s and B 4.25–7.75 s; only A is attributed, all of it to 0.
                    score.scoredMs shouldBe 7_000
                    score.attributedMs shouldBe 3_500
                    score.confusion shouldBe 0.0
                    score.purity shouldBe 1.0
                    score.coverage shouldBe 1.0
                    // B has no attributed time and 1 has no reference overlap, so neither is a second
                    // speaker of any majority: counting a zero overlap as a majority would make both 1.
                    score.overMerges shouldBe 0
                    score.overSplits shouldBe 0
                }
            }
        }
    })
