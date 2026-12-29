package stt.diarization.eval

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import stt.config.realSpeakerModelPath
import stt.process.ProcessRunner
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.name

/**
 * `gradle evalBaseline [--args="<labels dir> [calibration]"]`: prints the [reportLines] of the labelled set, by default
 * `workspaces/recordings/set` of the main checkout, with the commit and configuration that produced them. `calibration`
 * leaves the held-out recordings out.
 */
fun main(args: Array<String>) {
    require(args.size == 1 || (args.size == 2 && args[1] == "calibration")) { "usage: <labels dir> [calibration]" }
    val calibration = args.size == 2
    val modelPath = realSpeakerModelPath()
    runBlocking {
        val report = runBaseline(Path.of(args[0]), modelPath, calibration)
        val model = withContext(Dispatchers.IO) { Files.readAllBytes(modelPath) }
        val run =
            BaselineConfiguration(
                commit = currentCommit(),
                model = modelPath.name,
                modelSha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(model)),
                calibration = calibration,
            )
        reportLines(report, run).forEach(::println)
    }
}

/** The checked-out commit, marked when the working tree differs from it: its numbers are not the commit's then. */
private suspend fun currentCommit(): String {
    val commit = git("rev-parse", "HEAD").single()
    return if (git("status", "--porcelain").isEmpty()) commit else "$commit with uncommitted changes"
}

private suspend fun git(vararg args: String): List<String> {
    val result = ProcessRunner().run(listOf("git") + args)
    check(result.exitCode == 0) { "git ${args.joinToString(" ")} failed: ${result.stderr.joinToString("\n")}" }
    return result.stdout
}
