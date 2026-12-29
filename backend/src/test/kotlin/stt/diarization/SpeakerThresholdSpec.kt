package stt.diarization

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import stt.Integration
import stt.config.realSpeakerModelPath
import java.nio.file.Files
import java.util.Locale

class SpeakerThresholdSpec :
    BehaviorSpec({
        tags(Integration)

        given("the 18 LibriSpeech fixture clips of 6 readers (ADR 0032), whole and as excerpts of 1.5, 3, 5 and 8 s from 0.5 s on") {
            `when`("every pair within the whole clips and within each excerpt length is compared by cosine distance") {
                then("the speaker threshold misjudges at most 5 of the 616 pairs, and none of the whole clips or 5 s excerpts") {
                    // ADR 0032's measurement of the pinned model at 0.5448.
                    val ids =
                        Files
                            .list(librispeechClips())
                            .use { files -> files.map { it.fileName.toString() }.toList() }
                            .filter { it.endsWith(".flac") }
                            .map { it.removeSuffix(".flac") }
                            .sorted()
                    val pcms = decodeLibrispeech(tempdir("librispeech").toPath(), ids)
                    SpeakerModel.load(realSpeakerModelPath()).use { model ->
                        val embedder = Embeddings(model)

                        suspend fun embedded(
                            id: String,
                            startMs: Long,
                            endMs: Long,
                        ) = id to embedder.embed(pcmSource(pcms.getValue(id)), listOf(segment(startMs, endMs)))[0]

                        fun lengthMs(id: String) = pcms.getValue(id).size / 16L
                        val whole = ids.map { embedded(it, 0, lengthMs(it)) }
                        val excerpts =
                            listOf(1_500L, 3_000L, 5_000L, 8_000L).associateWith { ms ->
                                ids.filter { lengthMs(it) >= 500 + ms }.map { embedded(it, 500, 500 + ms) }
                            }

                        withClue("threshold $SPEAKER_DISTANCE_THRESHOLD") {
                            withClue("whole clips") { misclassifiedPairs(whole).shouldBeEmpty() }
                            withClue("5 s excerpts") { misclassifiedPairs(excerpts.getValue(5_000)).shouldBeEmpty() }
                            val sets = excerpts.values + listOf(whole)
                            sets.sumOf { it.size * (it.size - 1) / 2 }.shouldBe(616)
                            val misclassified = sets.flatMap(::misclassifiedPairs)
                            withClue(misclassified.joinToString("\n")) { misclassified.size.shouldBeLessThanOrEqual(5) }
                        }
                    }
                }
            }
        }
    })

/** Every pair of [items] on the wrong side of [SPEAKER_DISTANCE_THRESHOLD], described with its distance. */
private fun misclassifiedPairs(items: List<Pair<String, FloatArray>>): List<String> =
    items.indices.flatMap { a ->
        (a + 1 until items.size).mapNotNull { b ->
            val distance = 1.0 - dot(items[a].second, items[b].second)
            val sameSpeaker = items[a].first.substringBefore('-') == items[b].first.substringBefore('-')
            val wrong = if (sameSpeaker) distance >= SPEAKER_DISTANCE_THRESHOLD else distance < SPEAKER_DISTANCE_THRESHOLD
            if (wrong) "${items[a].first} vs ${items[b].first}: ${"%.4f".format(Locale.ROOT, distance)}" else null
        }
    }
