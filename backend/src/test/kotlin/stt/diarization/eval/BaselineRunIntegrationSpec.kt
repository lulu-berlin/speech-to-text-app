package stt.diarization.eval

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import stt.Integration
import stt.audio.FFMPEG
import stt.config.realSpeakerModelPath
import stt.diarization.librispeechClips
import stt.process.ProcessRunner
import java.nio.file.Files
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

class BaselineRunIntegrationSpec :
    BehaviorSpec({
        tags(Integration)

        given("a labels directory whose one recording is LibriSpeech speakers 1089, 1188 and 1089 joined, two segments per clip") {
            `when`("the baseline runs over it with the app's decoding and the real model, speakers auto") {
                then("the three turns are attributed without error, and no decoded audio is left behind") {
                    val labels = tempdir().toPath()
                    val clips = listOf("1089-134686-0002", "1188-133604-0025", "1089-134691-0023")
                    val list = tempdir().toPath().resolve("clips.txt")
                    Files.write(list, clips.map { "file '${librispeechClips().resolve("$it.flac")}'" })
                    val joined = labels.resolve("joined.flac").toString()
                    ProcessRunner()
                        .run(FFMPEG + listOf("-f", "concat", "-safe", "0", "-i", list.toString(), joined))
                        .exitCode shouldBe 0
                    // The clips hold 106000, 119200 and 123760 samples (their FLAC headers): 6625, 7450 and 7735 ms at 16 kHz.
                    Files.writeString(
                        labels.resolve("joined.turns.json"),
                        turnsJson(
                            listOf("Ann", "Bea"),
                            Turn(0, 0L to 3_300L, 3_300L to 6_625L),
                            Turn(1, 6_625L to 10_300L, 10_300L to 14_075L),
                            Turn(0, 14_075L to 17_900L, 17_900L to 21_810L),
                        ),
                    )
                    val files = labels.listDirectoryEntries().map { it.name }

                    val report = runBaseline(labels, realSpeakerModelPath(), calibration = false)

                    val row = report.rows.single()
                    row.name shouldBe "joined"
                    // 21810 ms less the 250 ms collars: one at each end, two at each of the two speaker changes. Ann
                    // speaks 6125 + 7235 ms of it, Bea 6950, each under one id of her own.
                    row.score shouldBe
                        DiarizationScore(
                            scoredMs = 20_310,
                            attributedMs = 20_310,
                            confusedMs = 0,
                            purityMs = 20_310,
                            coverageMs = 20_310,
                            overMerges = 0,
                            overSplits = 0,
                        )
                    row.mixed shouldBe MixedSegments(segments = 0, totalSegments = 6, ms = 0, totalMs = 21_810, extraSpeakers = 0)
                    row.runtimeMs shouldBeGreaterThan 0
                    report.aggregate.score shouldBe row.score
                    labels.listDirectoryEntries().map { it.name } shouldContainExactlyInAnyOrder files
                }
            }
        }
    })
