package stt.diarization.eval

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class ReportTextSpec :
    BehaviorSpec({
        given("a report over two recordings, one of them held out, and the commit and configuration of its run") {
            `when`("it is printed") {
                then("the commit and configuration come first, then a table of one line per recording and the aggregate") {
                    val report =
                        BaselineReport(
                            rows =
                                listOf(
                                    ReportRow(
                                        name = "change",
                                        heldOut = false,
                                        runtimeMs = 1_200,
                                        score = DiarizationScore(19_000, 19_000, 750, 18_250, 18_250, overMerges = 0, overSplits = 0),
                                        mixed = MixedSegments(1, 2, 8_000, 20_000, extraSpeakers = 1),
                                    ),
                                    ReportRow(
                                        name = "panel",
                                        heldOut = true,
                                        runtimeMs = 800,
                                        score = DiarizationScore(12_500, 12_500, 6_250, 9_000, 9_750, overMerges = 1, overSplits = 2),
                                        mixed = MixedSegments(0, 4, 0, 14_000, extraSpeakers = 0),
                                    ),
                                ),
                            aggregate =
                                ReportAggregate(
                                    runtimeMs = 2_000,
                                    score = DiarizationScore(31_500, 31_500, 7_000, 27_250, 28_000, overMerges = 1, overSplits = 2),
                                    mixed = MixedSegments(1, 6, 8_000, 34_000, extraSpeakers = 1),
                                ),
                        )
                    val run =
                        BaselineConfiguration(
                            commit = "0123abcd with uncommitted changes",
                            model = "campplus.onnx",
                            modelSha256 = "beef",
                            calibration = false,
                        )

                    // 750 / 19000 = 3.947 %, 18250 / 19000 = 96.053 %; pooled 7000 / 31500 = 22.222 %, 27250 / 31500 =
                    // 86.508 %, 28000 / 31500 = 88.889 %; mixed 1 / 6 = 16.667 % and 8 / 34 = 23.529 %.
                    reportLines(report, run) shouldBe
                        listOf(
                            "commit: 0123abcd with uncommitted changes",
                            "run: all recordings",
                            "model: campplus.onnx (sha256 beef), ONNX Runtime's default threads",
                            "speakers: auto, at most 8; distance threshold 0.5448; at least 6000 ms or 1/10 of the speech; " +
                                "segments under 500 ms not clustered",
                            "scoring: 250 ms collar; runtime is embedding and clustering, without decoding",
                            "",
                            "| recording | held out | scored s | attributed s | confusion | purity | coverage " +
                                "| over-merges | over-splits | mixed segments | mixed s | extra speakers | runtime s |",
                            "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |",
                            "| change | no | 19.000 | 19.000 | 3.95% | 96.05% | 96.05% " +
                                "| 0 | 0 | 1 of 2 (50.00%) | 8.000 of 20.000 (40.00%) | 1 | 1.200 |",
                            "| panel | yes | 12.500 | 12.500 | 50.00% | 72.00% | 78.00% " +
                                "| 1 | 2 | 0 of 4 (0.00%) | 0.000 of 14.000 (0.00%) | 0 | 0.800 |",
                            "| aggregate |  | 31.500 | 31.500 | 22.22% | 86.51% | 88.89% " +
                                "| 1 | 2 | 1 of 6 (16.67%) | 8.000 of 34.000 (23.53%) | 1 | 2.000 |",
                        )
                    reportLines(report, run.copy(calibration = true))[1] shouldBe "run: calibration, held-out recordings left out"
                }
            }
        }
    })
