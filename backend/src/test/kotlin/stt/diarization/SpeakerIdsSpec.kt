package stt.diarization

import ch.qos.logback.classic.Level
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import stt.pause.PauseGate
import stt.withCapturedLogs
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds

class SpeakerIdsSpec :
    BehaviorSpec({
        given("a 499 ms segment and a 500 ms segment, each with a voice of its own, among two long-segment speakers") {
            `when`("the speakers are labelled in auto mode") {
                then("the 499 ms segment is not clustered and takes no speaker slot; the 500 ms segment is clustered") {
                    // Every direction below is orthogonal to the others except within the A pair (distance 1 - 0.8 = 0.2)
                    // and the B pair (1 - 0.96 = 0.04), so every other distance is exactly 1, above the threshold.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(1.0)
                    val segments =
                        listOf(
                            // 4.5 s are clustered, so 450 ms are enough speech for a speaker.
                            segment(startMs = 0, endMs = 499), // C, short
                            segment(startMs = 1_000, endMs = 2_000), // A
                            segment(startMs = 2_000, endMs = 3_000), // A
                            segment(startMs = 3_000, endMs = 3_500), // D, exactly 500 ms
                            segment(startMs = 4_000, endMs = 5_000), // B
                            segment(startMs = 5_000, endMs = 6_000), // B
                        )
                    val embeddings =
                        arrayOf(
                            floatArrayOf(0f, 0f, 0f, 0f, 1f, 0f),
                            floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f),
                            floatArrayOf(0.8f, 0.6f, 0f, 0f, 0f, 0f),
                            floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f),
                            floatArrayOf(0f, 0f, 1f, 0f, 0f, 0f),
                            floatArrayOf(0f, 0f, 0.96f, 0.28f, 0f, 0f),
                        )
                    // Clustered rows 1-5 (A, A, D, B, B): merges B pair at 0.04, A pair at 0.2, then two at 1, which are
                    // not applied, so k = 3: A = 0, D = 1, B = 2 by first appearance. Row 0 is not clustered and keeps 0
                    // (every centroid is orthogonal to it, so no centroid is nearer than the first).
                    // Clustering row 0 as well would give four speakers, [0, 1, 1, 2, 3, 3]; leaving row 3 out would give
                    // two, [0, 0, 0, 0, 1, 1].
                    speakerIds(segments, embeddings, k = null, maxSpeakers = 8).shouldBe(listOf(0, 0, 0, 1, 2, 2))
                }
            }
        }

        given("a short segment between two segments of speaker A whose voice is nearer speaker B") {
            `when`("the speakers are labelled in auto mode") {
                then("the short segment is rescued to B, the nearest centroid, not to its neighbours' speaker") {
                    // Long rows 0, 2, 3, 4 (voices A, A2, B, B2) give heights 0.04, 0.2, 1, one of them above the
                    // threshold, so k = 2: A = 0, B = 1.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(1.0)
                    val segments =
                        listOf(
                            segment(startMs = 0, endMs = 2_000), // A
                            segment(startMs = 2_000, endMs = 2_300), // short
                            segment(startMs = 2_300, endMs = 4_300), // A
                            segment(startMs = 4_300, endMs = 6_300), // B
                            segment(startMs = 6_300, endMs = 8_300), // B
                        )
                    // Centroids: A = (1.8, 0.6) / sqrt(3.6) ≈ (0.949, 0.316) on dims 0-1; B = (1.96, 0.28) / sqrt(3.92)
                    // ≈ (0.990, 0.141) on dims 2-3. The short row (0.6, 0, 0.8, 0) has dot 0.6 · 0.949 ≈ 0.569 with A
                    // and 0.8 · 0.990 ≈ 0.792 with B, so it gets B = 1 (it would stay 0 without the rescue).
                    val embeddings = arrayOf(voiceA, floatArrayOf(0.6f, 0f, 0.8f, 0f), voiceA2, voiceB, voiceB2)

                    speakerIds(segments, embeddings, k = null, maxSpeakers = 8).shouldBe(listOf(0, 1, 0, 1, 1))
                }
            }
        }

        given("speakers A and B with 20 s of speech each, and between A's segments a third voice with a single 3 s segment, nearer B") {
            `when`("the speakers are labelled in auto mode") {
                then("the third voice is too little speech for a speaker of its own; its segment goes to B, the nearest speaker") {
                    // The third voice has dots 0.3 and 0.96 · 0.3 = 0.288 with B and B2, and 0 with A: it would join B at
                    // 1 - 0.294 = 0.706, above the threshold, so it is a cluster of its own. A-B distances are 1.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(0.7)
                    val segments =
                        listOf(
                            segment(startMs = 0, endMs = 10_000), // A
                            segment(startMs = 10_000, endMs = 13_000), // the third voice
                            segment(startMs = 13_000, endMs = 23_000), // A2
                            segment(startMs = 23_000, endMs = 33_000), // B
                            segment(startMs = 33_000, endMs = 43_000), // B2
                        )
                    val embeddings =
                        arrayOf(
                            floatArrayOf(1f, 0f, 0f, 0f, 0f),
                            floatArrayOf(0f, 0f, 0.3f, 0f, sqrt(0.91f)),
                            floatArrayOf(0.8f, 0.6f, 0f, 0f, 0f),
                            floatArrayOf(0f, 0f, 1f, 0f, 0f),
                            floatArrayOf(0f, 0f, 0.96f, 0.28f, 0f),
                        )

                    speakerIds(segments, embeddings, k = null, maxSpeakers = 8).shouldBe(listOf(0, 1, 0, 1, 1))
                }
            }
        }

        given("only segments shorter than 500 ms, two of speaker A and two of speaker B") {
            `when`("the speakers are labelled in auto mode") {
                then("all segments are clustered and the rescue leaves their labels unchanged") {
                    // Voices A, A2, B, B2: heights 0.04, 0.2, 1, one above the threshold, so k = 2: A = 0, B = 1.
                    // Without the fallback nothing is clustered and every label stays 0.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(1.0)
                    val segments =
                        listOf(
                            segment(startMs = 0, endMs = 300), // A
                            segment(startMs = 300, endMs = 600), // A
                            segment(startMs = 600, endMs = 900), // B
                            segment(startMs = 900, endMs = 1_200), // B
                        )
                    val embeddings = arrayOf(voiceA, voiceA2, voiceB, voiceB2)

                    speakerIds(segments, embeddings, k = null, maxSpeakers = 8).shouldBe(listOf(0, 0, 1, 1))
                }
            }
        }

        given("long and short segments whose embeddings are all zero, as for empty PCM") {
            `when`("the speakers are labelled in auto mode") {
                then("no centroid is non-zero, so the short segment keeps its label and labelling does not fail") {
                    // Two long zero rows: dot 0, distance 1 at or above the threshold, so n = 2 gives two speakers.
                    // Both centroids are zero, so the short row keeps its starting label 0.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(1.0)
                    val segments =
                        listOf(
                            segment(startMs = 0, endMs = 2_000),
                            segment(startMs = 2_000, endMs = 2_300), // short
                            segment(startMs = 2_300, endMs = 4_300),
                        )
                    val embeddings = Array(segments.size) { FloatArray(4) }

                    speakerIds(segments, embeddings, k = null, maxSpeakers = 8).shouldBe(listOf(0, 0, 1))
                }
            }
        }

        given("a short segment exactly as near to speaker B's centroid as to speaker C's") {
            `when`("the speakers are labelled in auto mode") {
                then("it takes the lower-numbered speaker, B") {
                    // A pair at 1 - 0.96 = 0.04 on dims 0-1; B and C pairs of the same shape at 1 - 0.8 = 0.2 on dims 2-3
                    // and 4-5; every cross distance is exactly 1. Long rows: heights 0.04, 0.2, 0.2, 1, 1, two above the
                    // threshold, so k = 3: A = 0, B = 1, C = 2.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(1.0)
                    val segments =
                        listOf(
                            segment(startMs = 0, endMs = 2_000), // A
                            segment(startMs = 2_000, endMs = 4_000), // A
                            segment(startMs = 4_000, endMs = 4_300), // short
                            segment(startMs = 4_300, endMs = 6_300), // B
                            segment(startMs = 6_300, endMs = 8_300), // B
                            segment(startMs = 8_300, endMs = 10_300), // C
                            segment(startMs = 10_300, endMs = 12_300), // C
                        )
                    // The B and C centroids hold the same values, ≈ (0.949, 0.316), on their own dims; the short row has
                    // the same s on B's and C's first dim, so both dot products are exactly s · 0.949 ≈ 0.671 (0 with A).
                    val s = sqrt(0.5f)
                    val embeddings =
                        arrayOf(
                            floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f),
                            floatArrayOf(0.96f, 0.28f, 0f, 0f, 0f, 0f),
                            floatArrayOf(0f, 0f, s, 0f, s, 0f),
                            floatArrayOf(0f, 0f, 1f, 0f, 0f, 0f),
                            floatArrayOf(0f, 0f, 0.8f, 0.6f, 0f, 0f),
                            floatArrayOf(0f, 0f, 0f, 0f, 1f, 0f),
                            floatArrayOf(0f, 0f, 0f, 0f, 0.8f, 0.6f),
                        )

                    speakerIds(segments, embeddings, k = null, maxSpeakers = 8).shouldBe(listOf(0, 0, 1, 1, 1, 2, 2))
                }
            }
        }

        given("speakers A (two long segments and a short one), B (two long segments) and C (one long segment)") {
            `when`("the speakers are labelled in auto mode, once with the real summary and once with a failing one") {
                then(
                    "the summary logs each speaker's within-cosine and the cluster-to-cluster cosines; a failing summary is logged, not thrown",
                ) {
                    // Long rows A, A2, B, B2, C: dots A·A2 = 0.8, B·B2 = 0.96, A2·B2 = 0.6 · 0.28 = 0.168, all others 0.
                    // Merges B pair at 0.04, A pair at 0.2, A-B at (1 + 1 + 1 + 0.832) / 4 = 0.958, then C at 1; the last
                    // two are above the threshold, so k = 3: A = 0, B = 1, C = 2. The short row equals A and is rescued to
                    // A, but the summary covers only the clustered rows.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(1.0)
                    val segments =
                        listOf(
                            segment(startMs = 0, endMs = 2_000), // A
                            segment(startMs = 2_000, endMs = 2_300), // short, A
                            segment(startMs = 2_300, endMs = 4_300), // A2
                            segment(startMs = 4_300, endMs = 6_300), // B
                            segment(startMs = 6_300, endMs = 8_300), // B2
                            segment(startMs = 8_300, endMs = 10_300), // C
                        )
                    val embeddings =
                        arrayOf(
                            voiceA,
                            voiceA, // the short row equals A
                            voiceA2,
                            floatArrayOf(0f, 0f, 1f, 0f),
                            floatArrayOf(0f, 0.28f, 0.96f, 0f),
                            floatArrayOf(0f, 0f, 0f, 1f),
                        )
                    val expectedSpeakerIds = listOf(0, 0, 0, 1, 1, 2)

                    // Within-cosine: mean off-diagonal dot, 1.0 for a single member. Cross: mean of all A-B dots
                    // = 0.168 / 4 = 0.042; A-C and B-C are 0.
                    withCapturedLogs("stt.diarization.SpeakerSummary", Level.INFO) { events ->
                        speakerIds(segments, embeddings, k = null, maxSpeakers = 8).shouldBe(expectedSpeakerIds)

                        events.map { it.level to it.formattedMessage }.shouldBe(
                            listOf(
                                Level.INFO to "speaker 1: 2 segments, within-cos 0.800",
                                Level.INFO to "speaker 2: 2 segments, within-cos 0.960",
                                Level.INFO to "speaker 3: 1 segments, within-cos 1.000",
                                Level.INFO to "cluster-to-cluster cosine: 1-2 0.042  1-3 0.000  2-3 0.000",
                            ),
                        )
                    }

                    withCapturedLogs("stt.diarization.SpeakerSummary") { events ->
                        speakerIds(segments, embeddings, k = null, maxSpeakers = 8, summary = { _, _ -> error("boom") })
                            .shouldBe(expectedSpeakerIds)

                        events.map { it.level to it.throwableProxy?.message }.shouldBe(listOf(Level.WARN to "boom"))
                    }
                }
            }
        }

        given("four long segments with orthogonal embeddings (three merges), labelled with a fixed count of 4") {
            `when`("pausing in the callback of merge 1 and resuming, then cancelling in it, without and with a gate") {
                then("clustering suspends between merges and resumes; a cancel stops it before the next merge") {
                    // ADR 0004: in-JVM phases pause cooperatively between steps. All distances are 1, so the merges are
                    // (0, 1), (0, 2), (0, 3) by the tie rule; k = 4 applies none of them: [0, 1, 2, 3].
                    val segments = List(4) { segment(startMs = it * 2_000L, endMs = (it + 1) * 2_000L) }
                    val embeddings = Array(4) { row -> FloatArray(4) { if (it == row) 1f else 0f } }

                    val gate = PauseGate()
                    val paused =
                        async {
                            speakerIds(segments, embeddings, k = 4, maxSpeakers = 8, gate = gate) { done, _ ->
                                if (done == 1) gate.pause()
                            }
                        }
                    withTimeoutOrNull(500.milliseconds) { paused.await() }.shouldBe(null)
                    gate.resume()
                    paused.await().shouldBe(listOf(0, 1, 2, 3))

                    for (cancelGate in listOf(null, PauseGate())) {
                        val mergesDone = mutableListOf<Int>()
                        lateinit var job: Deferred<List<Int>>
                        job =
                            async(start = CoroutineStart.LAZY) {
                                speakerIds(segments, embeddings, k = 4, maxSpeakers = 8, gate = cancelGate) { done, _ ->
                                    mergesDone.add(done)
                                    if (done == 1) job.cancel()
                                }
                            }
                        job.start()

                        withClue(if (cancelGate == null) "without a pause gate" else "with a pause gate") {
                            shouldThrow<CancellationException> { job.await() }
                            mergesDone.shouldBe(listOf(1))
                        }
                    }
                }
            }
        }
    })

// Two voices on orthogonal planes, so every A-B distance is exactly 1: A on dims 0-1 (A-A2 at 1 - 0.8 = 0.2), B on
// dims 2-3 (B-B2 at 1 - 0.96 = 0.04).
private val voiceA = floatArrayOf(1f, 0f, 0f, 0f)
private val voiceA2 = floatArrayOf(0.8f, 0.6f, 0f, 0f)
private val voiceB = floatArrayOf(0f, 0f, 1f, 0f)
private val voiceB2 = floatArrayOf(0f, 0f, 0.96f, 0.28f)
