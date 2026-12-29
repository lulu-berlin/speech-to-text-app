package stt.diarization

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class ClusteringSpec :
    BehaviorSpec({
        given("zero or one clustered segment") {
            `when`("they are clustered in auto mode or with a fixed count") {
                then("every label is 0") {
                    val none = emptyArray<FloatArray>()
                    val one = arrayOf(floatArrayOf(0.6f, 0.8f))

                    labels(none, k = null, maxSpeakers = 8).shouldBe(emptyList())
                    labels(none, k = 3, maxSpeakers = 8).shouldBe(emptyList())
                    labels(one, k = null, maxSpeakers = 8).shouldBe(listOf(0))
                    labels(one, k = 3, maxSpeakers = 8).shouldBe(listOf(0))
                }
            }
        }

        given("two segments in auto mode") {
            `when`("their merge height is just below the speaker threshold, or at or above it") {
                then("below yields one speaker, at or above yields two speakers") {
                    // The distance of (1, 0) and (c, s) is exactly 1 - c, because their dot product is c. The
                    // largest float c with 1 - c <= 1 - threshold gives the smallest float32 distance at or above
                    // the threshold; the next float up gives the largest distance below it.
                    val boundary = 1.0 - SPEAKER_DISTANCE_THRESHOLD
                    val atOrAbove = boundary.toFloat().let { if (it.toDouble() > boundary) Math.nextDown(it) else it }
                    val below = Math.nextUp(atOrAbove)

                    fun pair(c: Float) = arrayOf(floatArrayOf(1f, 0f), floatArrayOf(c, sqrt(1f - c * c)))

                    labels(pair(below), k = null, maxSpeakers = 8).shouldBe(listOf(0, 0))
                    labels(pair(atOrAbove), k = null, maxSpeakers = 8).shouldBe(listOf(0, 1))
                }
            }
        }

        given("four unit vectors at 0°, 20°, 50° and 120°") {
            `when`("they are merged by UPGMA") {
                then("each merge height is the mean distance over all member pairs of the two merged clusters") {
                    // Pairwise distances: 0-1 = d(20°) ≈ 0.060, 1-2 = d(30°) ≈ 0.134, 0-2 = d(50°) ≈ 0.357,
                    // 2-3 = d(70°) ≈ 0.658, 1-3 = d(100°) ≈ 1.174, 0-3 = d(120°) = 1.5.
                    // Merge 1: {0} + {1} at d(20°), the smallest distance.
                    // Merge 2: {0, 1} + {2} at (d(50°) + d(30°)) / 2 ≈ 0.246, below {0, 1}-{3} ≈ 1.337 and {2}-{3} ≈ 0.658.
                    // Merge 3: {0, 1, 2} + {3} at (d(120°) + d(100°) + d(70°)) / 3 ≈ 1.111 (unweighted: every segment
                    // counts once; the weighted WPGMA would give ((d(120°) + d(100°)) / 2 + d(70°)) / 2 ≈ 0.997).
                    val merges = upgmaMerges(arrayOf(unitAt(0.0), unitAt(20.0), unitAt(50.0), unitAt(120.0)))

                    merges.pairs().shouldBe(listOf(0 to 1, 0 to 2, 0 to 3))
                    merges[0].height.shouldBe(distanceAt(20.0).plusOrMinus(1e-6))
                    merges[1].height.shouldBe(((distanceAt(50.0) + distanceAt(30.0)) / 2).plusOrMinus(1e-6))
                    merges[2].height.shouldBe(((distanceAt(120.0) + distanceAt(100.0) + distanceAt(70.0)) / 3).plusOrMinus(1e-6))
                }
            }
        }

        given("pairs at exactly the same distance") {
            `when`("they are merged by UPGMA") {
                then("the lower-index pair is merged first: the lower row, then the lower column") {
                    // Every tie below is exact in float32: each tied dot product is the same single product 1 * c.
                    val c = 0.8f
                    val s = 0.6f
                    // Disjoint pairs in different rows: 0-1 and 2-3 both at 1 - c; all cross distances are 1.
                    val twoRows =
                        arrayOf(
                            floatArrayOf(1f, 0f, 0f, 0f),
                            floatArrayOf(c, s, 0f, 0f),
                            floatArrayOf(0f, 0f, 1f, 0f),
                            floatArrayOf(0f, 0f, c, s),
                        )
                    // Two pairs in the same row: 0-1 and 0-2 both at 1 - c; 1-2 at 1 - c², which is larger.
                    val oneRow =
                        arrayOf(
                            floatArrayOf(1f, 0f, 0f),
                            floatArrayOf(c, s, 0f),
                            floatArrayOf(c, 0f, s),
                        )

                    upgmaMerges(twoRows).pairs().shouldBe(listOf(0 to 1, 2 to 3, 0 to 2))
                    upgmaMerges(oneRow).pairs().shouldBe(listOf(0 to 1, 0 to 2))
                }
            }
        }

        given("three well-separated groups of two segments") {
            `when`("they are clustered in auto mode") {
                then("they yield three speakers") {
                    // Every cross-group distance is exactly 1, above the threshold.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(1.0)
                    // Merge heights in order: 0.04, 0.2, 0.4, 1, 1. The two merges at 1 are not applied, so k = 3.
                    labels(threeOrthogonalPairs(), k = null, maxSpeakers = 8).shouldBe(listOf(0, 0, 1, 1, 2, 2))
                }
            }
        }

        given("two similar voices and a very different one, two segments each") {
            `when`("they are clustered in auto mode with room for them, and with max_speakers 2") {
                then(
                    "they yield three speakers, although the last jump between merge heights is the largest; at most 2 joins the similar ones",
                ) {
                    // Pairs at cos²(22.5°) - sin²(22.5°) = cos(45°): three merges at 1 - 0.7071 ≈ 0.29. The centers of A
                    // and B are u apart in cosine and every A-B dot product is cos²(22.5°)·u = 0.4: a merge at 0.60. C is
                    // orthogonal to both: the last merge at 1.00. Jumps 0, 0, 0.31, 0.40: a cut at the largest would leave
                    // two speakers; two merges at or above 0.5448 are left out, so three.
                    val center = cos(Math.toRadians(22.5))
                    val spread = sin(Math.toRadians(22.5))
                    val u = 0.4 / (center * center)

                    fun pair(
                        voice: DoubleArray,
                        spreadDim: Int,
                    ) = listOf(spread, -spread).map { s ->
                        FloatArray(6) { d ->
                            (
                                if (d < 3) {
                                    center * voice[d]
                                } else if (d == spreadDim) {
                                    s
                                } else {
                                    0.0
                                }
                            ).toFloat()
                        }
                    }
                    val a = pair(doubleArrayOf(1.0, 0.0, 0.0), spreadDim = 3)
                    val b = pair(doubleArrayOf(u, sqrt(1 - u * u), 0.0), spreadDim = 4)
                    val c = pair(doubleArrayOf(0.0, 0.0, 1.0), spreadDim = 5)

                    val embeddings = (a + b + c).toTypedArray()

                    labels(embeddings, k = null, maxSpeakers = 8).shouldBe(listOf(0, 0, 1, 1, 2, 2))
                    labels(embeddings, k = null, maxSpeakers = 2).shouldBe(listOf(0, 0, 0, 0, 1, 1))
                }
            }
        }

        given("voices with just too little and just enough speech for a speaker, in a long and in a short recording") {
            `when`("they are clustered in auto mode") {
                then("6 s are enough, or a tenth of all speech when that is less; the rows of a smaller cluster get no speaker") {
                    val voices = Array(3) { row -> FloatArray(3) { if (it == row) 1f else 0f } }

                    suspend fun labels(vararg speechMs: Long) = clusterSegments(voices, speechMs, k = null, maxSpeakers = 8)

                    labels(40_000, 5_999, 40_000).shouldBe(listOf(0, null, 1))
                    labels(40_000, 6_000, 40_000).shouldBe(listOf(0, 1, 2))
                    // 9 s and 1 s make 10 s, a tenth of which is 1 s; 9.01 s and 0.99 s fall just short of it.
                    labels(4_500, 1_000, 4_500).shouldBe(listOf(0, 1, 2))
                    labels(4_500, 990, 4_510).shouldBe(listOf(0, null, 1))
                }
            }
        }

        given("twelve voices with a second of speech each, so that none has a tenth of it") {
            `when`("they are clustered in auto mode") {
                then("all of them count as speakers") {
                    val voices = orthogonalVoices(12)

                    clusterSegments(voices, LongArray(12) { 1_000 }, k = null, maxSpeakers = 20).shouldBe(List(12) { it })
                }
            }
        }

        given("twelve voices with 3 s of speech each, so that none has a tenth of it") {
            `when`("they are clustered in auto mode with max_speakers 8") {
                then("all of them count, and they are joined until eight speakers are left") {
                    // 36 s of speech, so a speaker needs 3.6 s. All distances are 1: no merge is below the threshold, and
                    // four of them bring the twelve voices down to eight.
                    val voices = orthogonalVoices(12)

                    clusterSegments(voices, LongArray(12) { 3_000 }, k = null, maxSpeakers = 8)
                        .toSet()
                        .shouldBe((0..7).toSet())
                }
            }

            `when`("two of them are nearer to each other than the rest and max_speakers is 11") {
                then("those two are joined") {
                    // Rows 4 and 9 are at 1 - 0.4 = 0.6, every other pair is at 1.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(0.6)
                    val voices = orthogonalVoices(12)
                    voices[9][4] = 0.4f
                    voices[9][9] = sqrt(0.84f)

                    clusterSegments(voices, LongArray(12) { 3_000 }, k = null, maxSpeakers = 11)
                        .shouldBe(listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 4, 9, 10))
                }
            }
        }

        given("speakers A, B and C with 40 s of speech each, and two other voices that reach 6 s only together") {
            `when`("they are clustered in auto mode with max_speakers 2") {
                then("the nearest speakers, A and B, are joined; the two voices together take no speaker's place") {
                    // 126 s of speech, so a speaker needs 6 s. Distances: the two voices 1 - 0.4 = 0.6, A-B 1 - 0.3 = 0.7,
                    // A-C and B-C 1 - 0.2 = 0.8, every other pair 1. The tree joins the two voices, then A-B, then AB-C.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(0.6)
                    val embeddings =
                        arrayOf(
                            floatArrayOf(sqrt(0.3f), sqrt(0.7f), 0f, 0f, 0f, 0f), // A
                            floatArrayOf(sqrt(0.3f), 0f, sqrt(0.7f), 0f, 0f, 0f), // B
                            floatArrayOf(0.2f / sqrt(0.3f), 0f, 0f, sqrt(1f - 0.04f / 0.3f), 0f, 0f), // C
                            floatArrayOf(0f, 0f, 0f, 0f, 1f, 0f),
                            floatArrayOf(0f, 0f, 0f, 0f, 0.4f, sqrt(0.84f)),
                        )

                    clusterSegments(embeddings, longArrayOf(40_000, 40_000, 40_000, 3_000, 3_000), k = null, maxSpeakers = 2)
                        .shouldBe(listOf(0, 0, 1, null, null))
                }
            }
        }

        given("two similar speakers and a very different voice with too little speech") {
            `when`("they are clustered in auto mode with max_speakers 2") {
                then("the small cluster takes no speaker's place: the two similar speakers stay apart") {
                    // A-B at 1 - 0.4 = 0.6, the third voice at 1 from both: the first merge of the tree is A-B.
                    val embeddings = arrayOf(floatArrayOf(1f, 0f, 0f), floatArrayOf(0.4f, sqrt(0.84f), 0f), floatArrayOf(0f, 0f, 1f))

                    clusterSegments(embeddings, longArrayOf(40_000, 40_000, 3_000), k = null, maxSpeakers = 2)
                        .shouldBe(listOf(0, 1, null))
                }
            }
        }

        given("orthogonal segments, so every merge height is 1") {
            `when`("they are clustered in auto mode") {
                then("the count is clamped to max_speakers") {
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(1.0)
                    // No merge is below the threshold, so k = n, clamped to maxSpeakers. n = 4, maxSpeakers = 2: the merges
                    // are (0, 1), (0, 2), (0, 3) (ties go to the lower pair); applying the first two leaves {0, 1, 2} and {3}.
                    labels(orthogonalVoices(2), k = null, maxSpeakers = 1).shouldBe(listOf(0, 0))
                    labels(orthogonalVoices(3), k = null, maxSpeakers = 1).shouldBe(listOf(0, 0, 0))
                    labels(orthogonalVoices(4), k = null, maxSpeakers = 2).shouldBe(listOf(0, 0, 0, 1))
                }
            }
        }

        given("three segments whose last merge is below the speaker threshold") {
            `when`("they are clustered in auto mode") {
                then("they yield one speaker (ADR 0027)") {
                    // Unit vectors at 0°, 10° and 30°: merge 1 is {0} + {1} at d(10°) ≈ 0.015; merge 2 is {0, 1} + {2}
                    // at (d(30°) + d(20°)) / 2 ≈ 0.097, the last and highest merge.
                    val lastHeight = (distanceAt(30.0) + distanceAt(20.0)) / 2
                    lastHeight.shouldBeLessThan(SPEAKER_DISTANCE_THRESHOLD)

                    labels(arrayOf(unitAt(0.0), unitAt(10.0), unitAt(30.0)), k = null, maxSpeakers = 8).shouldBe(listOf(0, 0, 0))
                }
            }
        }

        given("three groups of two segments on orthogonal planes") {
            `when`("they are clustered with a fixed count and max_speakers 1") {
                then("they yield exactly k speakers, k clamped to [1, n], ignoring max_speakers") {
                    // Merges in order: (4, 5) at 0.04, (0, 1) at 0.2, (2, 3) at 0.4, then (0, 2) and (0, 4) at 1 (ties
                    // go to the lower pair). A count k applies the first 6 - k merges.
                    val embeddings = threeOrthogonalPairs()

                    // k = 2: four merges leave {0, 1, 2, 3} and {4, 5}.
                    labels(embeddings, k = 2, maxSpeakers = 1).shouldBe(listOf(0, 0, 0, 0, 1, 1))
                    // k = 4: two merges leave {0, 1}, {2}, {3} and {4, 5}.
                    labels(embeddings, k = 4, maxSpeakers = 1).shouldBe(listOf(0, 0, 1, 2, 3, 3))
                    labels(embeddings, k = 1, maxSpeakers = 1).shouldBe(listOf(0, 0, 0, 0, 0, 0))
                    // Clamped: k = 0 counts as 1, k = 10 as n = 6 (no merge applied).
                    labels(embeddings, k = 0, maxSpeakers = 1).shouldBe(listOf(0, 0, 0, 0, 0, 0))
                    labels(embeddings, k = 10, maxSpeakers = 1).shouldBe(listOf(0, 1, 2, 3, 4, 5))
                }
            }
        }

        given("speakers A, B, A, B in segment order, where the B pair merges first") {
            `when`("they are clustered in auto mode or with a fixed count of 2") {
                then("A, appearing first, is speaker 0 and B is speaker 1") {
                    // A and B on orthogonal planes (cross distances exactly 1, above the threshold); A pair (rows 0, 2)
                    // at 1 - 0.8 = 0.2, B pair (rows 1, 3) at 1 - 0.96 = 0.04. Merges: (1, 3) at 0.04, (0, 2) at 0.2,
                    // (0, 1) at 1, the only one not applied, so auto k = 2, like the fixed count. The cut keeps the
                    // B pair's merge first, but numbering follows segment order: row 0 (A) gets 0, row 1 (B) gets 1.
                    SPEAKER_DISTANCE_THRESHOLD.shouldBeLessThan(1.0)
                    val embeddings =
                        arrayOf(
                            floatArrayOf(1f, 0f, 0f, 0f),
                            floatArrayOf(0f, 0f, 1f, 0f),
                            floatArrayOf(0.8f, 0.6f, 0f, 0f),
                            floatArrayOf(0f, 0f, 0.96f, 0.28f),
                        )

                    labels(embeddings, k = null, maxSpeakers = 8).shouldBe(listOf(0, 1, 0, 1))
                    labels(embeddings, k = 2, maxSpeakers = 8).shouldBe(listOf(0, 1, 0, 1))
                }
            }
        }

        given("random matrices and a tied matrix") {
            `when`("the merges are compared with the naive O(n³) reference") {
                then("every height matches, and every pair matches except where an exact height tie lets it differ") {
                    // Differential over random L2-normalized 512-d matrices: exact double ties are effectively impossible, so
                    // the pair order must match the reference exactly; the hand-built tied matrix exercises the accepted exception
                    // (a pair may differ only where its height ties with another in the same merge sequence).
                    for ((seed, n) in listOf(1L to 2, 2L to 3, 3L to 5, 4L to 8, 5L to 17)) {
                        val embeddings = randomNormalizedMatrix(seed, n)
                        withClue("random seed $seed, n $n") {
                            assertMatchesReference(upgmaMerges(embeddings), naiveUpgmaMerges(embeddings))
                        }
                    }
                    withClue("tied matrix") {
                        val embeddings = tiedMatrix()
                        assertMatchesReference(
                            upgmaMerges(embeddings),
                            naiveUpgmaMerges(embeddings),
                        )
                    }
                }
            }
        }

        given("a tie-heavy matrix") {
            `when`("clustering runs twice on the same input") {
                then("both runs produce the identical merge sequence") {
                    // The four merges tied at 0.2 and the three tied at 1 (see [tiedMatrix]) may pair differently from
                    // the item 09 order — accepted — but a given input must always resolve the same way.
                    upgmaMerges(tiedMatrix()).shouldBe(upgmaMerges(tiedMatrix()))
                }
            }
        }

        given("random L2-normalized matrices without exact distance ties") {
            `when`("the labels are compared with the naive reference, auto and fixed counts") {
                then("they match") {
                    for ((seed, n) in listOf(11L to 4, 12L to 9, 13L to 20, 14L to 36)) {
                        val embeddings = randomNormalizedMatrix(seed, n)
                        for (k in listOf(null, 2, 3, 7)) {
                            withClue("seed $seed, n $n, k $k") {
                                labels(embeddings, k = k, maxSpeakers = 8)
                                    .shouldBe(naiveClusterSegments(embeddings, k = k, maxSpeakers = 8))
                            }
                        }
                    }
                }
            }
        }
    })

/** [clusterSegments] of rows with 10 s of speech each, so every cluster has enough for a speaker. */
private suspend fun labels(
    embeddings: Array<FloatArray>,
    k: Int?,
    maxSpeakers: Int,
) = clusterSegments(embeddings, LongArray(embeddings.size) { 10_000 }, k, maxSpeakers)

/**
 * Three groups of two unit vectors, each group on its own plane, so every cross-group distance is exactly 1. Within-group
 * distances `1 - c`: 0.2 (rows 0-1), 0.4 (rows 2-3), 0.04 (rows 4-5).
 */
private fun threeOrthogonalPairs() =
    arrayOf(
        floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f),
        floatArrayOf(0.8f, 0.6f, 0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 1f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0.6f, 0.8f, 0f, 0f),
        floatArrayOf(0f, 0f, 0f, 0f, 1f, 0f),
        floatArrayOf(0f, 0f, 0f, 0f, 0.96f, 0.28f),
    )

/** The merged `(i, j)` index pairs, in merge order. */
private fun List<Merge>.pairs() = map { it.i to it.j }

/** [n] voices with one row each, every two of them at distance 1. */
private fun orthogonalVoices(n: Int) = Array(n) { row -> FloatArray(n) { if (it == row) 1f else 0f } }

/** The unit vector at [degrees] in the plane. */
private fun unitAt(degrees: Double) = floatArrayOf(cos(Math.toRadians(degrees)).toFloat(), sin(Math.toRadians(degrees)).toFloat())

/** The cosine distance `1 - cos` of two unit vectors [degrees] apart. */
private fun distanceAt(degrees: Double) = 1 - cos(Math.toRadians(degrees))

/**
 * Asserts [merges] matches the naive reference: every height matches (within 1e-12, because the chain-on-demand
 * distance arithmetic rounds differently from the weighted-matrix updates)and every pair matches, except that a pair may
 * differ where its height ties exactly with another height in the same sequence (recognized within 1e-9; the accepted,
 * documented exception of the NN-chain switch).
 */
private fun assertMatchesReference(
    merges: List<Merge>,
    naive: List<Merge>,
) {
    naive.size.shouldBe(merges.size)
    for (i in naive.indices) {
        withClue(
            "merge $i: within-tolerance heights but pair (${merges[i].i}, ${merges[i].j}) vs (${naive[i].i}, ${naive[i].j})",
        ) {
            abs(merges[i].height - naive[i].height).shouldBeLessThan(1e-12)
            if (merges[i].i != naive[i].i || merges[i].j != naive[i].j) {
                withClue("pair differs without an exact height tie") {
                    naive.indices
                        .any { k -> k != i && abs(naive[i].height - naive[k].height) < 1e-9 }
                        .shouldBeTrue()
                }
            }
        }
    }
}

/** [n] random rows in 512 dims,L2-normalized (as embeddings are), deterministic per [seed]. */
private fun randomNormalizedMatrix(
    seed: Long,
    n: Int,
): Array<FloatArray> {
    val random = Random(seed)
    return Array(n) {
        l2Normalize(FloatArray(512) { random.nextFloat() * 2f - 1f })
    }
}

/**
 * Eight unit vectors as four pairs on orthogonal planes, all at distance   1 -   0.8; every cross distance is
 * exactly 1: four merges tie at   0.2and three at   1, so the pair order at each tied height is free.
 */
private fun tiedMatrix(): Array<FloatArray> {
    fun row(
        base: Int,
        first: Float,
    ): FloatArray =
        FloatArray(8) { d ->
            when {
                d == base -> first
                d == base + 1 -> 1f - first
                else -> 0f
            }
        }
    return (0 until 4)
        .flatMap { p ->
            val base = p * 2
            listOf(
                row(base, 1f),
                row(base, 0.2f),
            )
        }.toTypedArray()
}
