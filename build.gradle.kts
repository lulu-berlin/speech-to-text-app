// Root Gradle build for human developers without Nix (roadmap item 33). The version
// manifest (versions.json) is the single source for every pinned version and
// download (`checkVersions` fails when it drifts from the wrapper or the locked
// nixpkgs - cycle 1). `run` builds the backend (composite build) and the frontend
// (node-plugin subproject), fetches and sha256-verifies the runtime tools and models
// into the Gradle user home, prepends the managed tools' directories to PATH
// (ADR 0047: no STT_WHISPER_CLI/STT_FFMPEG) and starts the backend with the STT_*
// environment resolved from versions.json.
import groovy.json.JsonSlurper
import org.gradle.jvm.toolchain.JavaLanguageVersion
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.Properties
import java.util.concurrent.TimeUnit

plugins {
    // java-base only: gives the root build the javaToolchains service (the JDK-21
    // runtime resolution) without java compilation tasks.
    id("java-base")
}

val manifest = JsonSlurper().parse(rootProject.file("versions.json")) as Map<*, *>

tasks.register("checkVersions") {
    group = "verification"
    description =
        "Fail when the committed versions.json drifts from the Gradle wrapper, the locked nixpkgs or rust-toolchain.toml (roadmap items 33, 66)"
    doLast {
        // 1. The wrapper's Gradle version must match the manifest (both are committed copies).
        val wrapperProperties = Properties()
        rootProject.file("gradle/wrapper/gradle-wrapper.properties").inputStream().use(wrapperProperties::load)
        val distributionUrl = wrapperProperties.getProperty("distributionUrl")
        val wrapperVersion =
            Regex("gradle-([^/]+)-bin\\.zip").find(distributionUrl)?.groupValues?.get(1)
                ?: throw GradleException("Cannot parse the Gradle version from distributionUrl: $distributionUrl")
        val manifestGradle = manifest["gradle"] as String
        if (wrapperVersion != manifestGradle) {
            throw GradleException(
                "versions.json pins Gradle $manifestGradle but the wrapper " +
                    "(gradle/wrapper/gradle-wrapper.properties) is $wrapperVersion. " +
                    "Run 'gradle wrapper --gradle-version $manifestGradle' at the repository root and commit the result.",
            )
        }

        // 2. The manifest must be generated from the nixpkgs rev flake.lock pins; a
        //    nixpkgs bump changes every nixpkgs-derived version at once.
        val lock = JsonSlurper().parse(rootProject.file("flake.lock")) as Map<*, *>
        val lockRev = (((lock["nodes"] as Map<*, *>)["nixpkgs"] as Map<*, *>)["locked"] as Map<*, *>)["rev"] as String
        val manifestRev = manifest["nixpkgsRev"] as String
        if (lockRev != manifestRev) {
            throw GradleException(
                "versions.json was generated from nixpkgs ${manifestRev.take(12)} but flake.lock pins ${lockRev.take(12)}. " +
                    "On a machine with Nix, run 'nix run .#update-versions' at the repository root and commit the result.",
            )
        }

        // 2b. devenv follows the flake's pin (ADR 0036): devenv.yaml's nixpkgs rev must be the one
        //     flake.lock pins, so a bump cannot leave the shell invisibly on the old nixpkgs. The
        //     flake's devenv-pin-sync check holds the same pair (and devenv.lock) for Nix builds.
        val devenvRev =
            Regex("""nixpkgs/([0-9a-f]{40})""")
                .find(rootProject.file("devenv.yaml").readText())
                ?.groupValues
                ?.get(1)
                ?: throw GradleException("devenv.yaml must pin nixpkgs as github:NixOS/nixpkgs/<rev>")
        if (devenvRev != lockRev) {
            throw GradleException(
                "devenv.yaml pins nixpkgs ${devenvRev.take(12)} but flake.lock pins ${lockRev.take(12)}. " +
                    "Run 'devenv update' (or fix devenv.yaml) and commit devenv.yaml/devenv.lock.",
            )
        }

        // 3. Windows (roadmap item 49): the platform is supported and every tool the bootstrap
        //    downloads, plus the desktop's JDK, has a pinned x86_64-windows artifact. The download,
        //    sha256 check and .exe resolution run on Windows; this keeps the manifest honest on
        //    any host, since the bootstrap reads the committed versions.json without Nix.
        fun verifyWindowsPins() {
            val windowsPlatform = "x86_64-windows"
            if (windowsPlatform !in supportedPlatforms) {
                throw GradleException(
                    "supportedPlatforms has no $windowsPlatform, so versions.json has no Windows tool pins " +
                        "(supported: ${supportedPlatforms.joinToString()}).",
                )
            }
            val downloads = manifest["downloads"] as Map<*, *>
            val whisperVersion = manifest["whisperCpp"] as String
            val ffmpegAsset = manifest["ffmpegAsset"] as String
            val windowsAssets =
                mapOf(
                    "whisper-cli" to
                        "releases/download/whisper-cpp-$whisperVersion/whisper-cpp-$whisperVersion-x86_64-windows.tar.gz",
                    // The audio-only single binary (roadmap item 68): the release tag and the asset
                    // name, so a pin on another tag or another artifact cannot pass.
                    "ffmpeg" to
                        "releases/download/ffmpeg-$ffmpegAsset/ffmpeg-audio-only-$ffmpegAsset-x86_64-windows.tar.gz",
                    "temurin-jdk" to "windows_hotspot",
                )
            for ((tool, asset) in windowsAssets) {
                val table = downloads[tool] as Map<*, *>?
                val entry =
                    (table?.get(windowsPlatform) as Map<*, *>?)
                        ?: throw GradleException("versions.json has no $tool download for $windowsPlatform")
                val url = entry["url"] as String?
                if (url == null || !url.contains(asset)) {
                    throw GradleException("versions.json's $tool pin for $windowsPlatform must point at $asset, got $url")
                }
                val sha = entry["sha256"] as String?
                if (sha == null || !Regex("[0-9a-f]{64}").matches(sha)) {
                    throw GradleException("versions.json's $tool pin for $windowsPlatform needs a 64-hex sha256, got $sha")
                }
            }
        }

        verifyWindowsPins()

        // 4. Rust (roadmap item 66): rustup builds the client workspace with the toolchain
        //    client/rust-toolchain.toml names, Nix with the locked nixpkgs' rustc that versions.json
        //    records; both must be the same version.
        val toolchainFile = rootProject.file("client/rust-toolchain.toml")
        val toolchainRust =
            Regex("""(?m)^channel\s*=\s*"([^"]+)"""").find(toolchainFile.readText())?.groupValues?.get(1)
                ?: throw GradleException("Cannot find the toolchain channel in client/rust-toolchain.toml")
        val manifestRust = manifest["rust"] as String
        if (toolchainRust != manifestRust) {
            throw GradleException(
                "versions.json pins Rust $manifestRust but client/rust-toolchain.toml names $toolchainRust. " +
                    "Set the toolchain's channel to $manifestRust and commit it.",
            )
        }

        logger.lifecycle(
            "checkVersions: versions.json is in sync (Gradle $manifestGradle, nixpkgs ${lockRev.take(12)}, " +
                "Rust $manifestRust, Windows pins present)",
        )
    }
}

// ---- platform: Linux x64 and Windows x64 supported, macOS best-effort (no testing) ----
// Null on any other OS/architecture. Tasks that need no downloaded tool (checkVersions)
// still run there; a build that would download or start one fails before any task runs.
val osName = System.getProperty("os.name").lowercase(Locale.ROOT)
val osArch = System.getProperty("os.arch").lowercase(Locale.ROOT)
// The same Nix system names the flake renders (roadmap item 90): one vocabulary for the
// manifest's keys, the bootstrap's lookup and the error messages. A platform not in the list
// is unsupported; Intel macOS is not a Nix double at the pinned nixpkgs.
val supportedPlatforms = (manifest["supportedPlatforms"] as List<*>).map { it as String }
val platform: String? =
    when {
        osName.contains("mac") && osArch == "aarch64" -> "aarch64-darwin"
        osName.contains("mac") -> "x86_64-darwin"
        osName.contains("windows") && (osArch == "amd64" || osArch == "x86_64") -> "x86_64-windows"
        osName.contains("linux") && (osArch == "amd64" || osArch == "x86_64") -> "x86_64-linux"
        else -> null
    }

fun requirePlatform(): String =
    platform?.takeIf { it in supportedPlatforms } ?: throw GradleException(
        "The Gradle bootstrap does not support this platform: $osName/$osArch. " +
            "Supported: ${supportedPlatforms.joinToString()} (Linux x64, Windows x64 and Apple Silicon macOS; " +
            "Intel macOS is unsupported).",
    )

/** A managed tool's file name on this platform: Windows executables carry `.exe` (roadmap item 49). */
fun platformExecutable(name: String): String = if (requirePlatform().endsWith("-windows")) "$name.exe" else name

// Every task that downloads or runs a managed tool: prepareRuntime (whisper-cli, ffmpeg,
// models; run, dev and e2e depend on it) and e2eInstall (node/pnpm; e2eBrowsers,
// e2eSystemDeps and e2e depend on it). Checked once the task graph is known, so the
// build fails before its first task, not halfway through the frontend's node setup.
gradle.taskGraph.whenReady {
    if (allTasks.any { it.project == rootProject && it.name in setOf("prepareRuntime", "e2eInstall") }) {
        requirePlatform()
    }
}

// Downloads are cached under the Gradle user home, so a second clone reuses them.
val sttCache =
    File(
        System.getenv("GRADLE_USER_HOME") ?: File(System.getProperty("user.home"), ".gradle").absolutePath,
        "stt-app",
    )

fun sha256(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

// Fetches url into file once. An answer that asking again cannot change (a 4xx other than a
// timeout or a rate limit) is a GradleException; a missing asset is a FileNotFoundException;
// everything else that goes wrong on the way is an IOException.
fun fetch(
    url: String,
    file: File,
) {
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    connection.connectTimeout = 30_000
    connection.readTimeout = 60_000
    val status = connection.responseCode
    if (status in 400..499 && status !in listOf(404, 408, 410, 429)) {
        throw GradleException("Download of $url was refused: HTTP $status")
    }
    connection.inputStream.use { input -> file.outputStream().use { output -> input.copyTo(output) } }
    val expectedBytes = connection.contentLengthLong
    if (expectedBytes >= 0 && file.length() != expectedBytes) {
        throw IOException("Download of $url was cut off after ${file.length()} of $expectedBytes bytes")
    }
}

// fetch, tried again when the failure can pass by itself: a dropped or stalled connection, a
// rate limit or a server error (one 503 for a fixture failed a whole CI job, run 52012025105).
fun fetchWithRetries(
    url: String,
    file: File,
) {
    val attempts = 5
    for (attempt in 1..attempts) {
        try {
            return fetch(url, file)
        } catch (e: FileNotFoundException) {
            throw e
        } catch (e: IOException) {
            if (attempt == attempts) throw e
            val seconds = 1L shl attempt
            logger.warn("Download attempt $attempt of $attempts failed ($e); trying again in $seconds s")
            TimeUnit.SECONDS.sleep(seconds)
        }
    }
}

// Ensures target holds the bytes versions.json pins for url. A cached file is checked
// on every run (about 0.5 s of hashing for all tools and models): if it matches it is
// used without any network access (item 33: a second run downloads nothing), if not
// (a damaged or tampered cache) it is downloaded again.
fun downloadVerified(
    url: String,
    expectedSha256: String,
    target: File,
) {
    if (target.isFile) {
        val cached = sha256(target)
        if (cached == expectedSha256) return
        logger.warn("Cached ${target.name} does not match versions.json (sha256 $cached, expected $expectedSha256); downloading it again")
        target.delete()
    }
    logger.lifecycle("Downloading $url")
    target.parentFile.mkdirs()
    val tmp = File.createTempFile("stt-download", ".part", target.parentFile)
    try {
        try {
            fetchWithRetries(url, tmp)
        } catch (e: FileNotFoundException) {
            // HttpURLConnection reports 404/410 this way: the pinned asset was removed upstream.
            throw GradleException(
                "Download no longer exists upstream (HTTP 404): $url. Nothing is missing on this machine: " +
                    "the pin in versions.json must move to an available release (nix/versions.nix, then " +
                    "'nix run .#update-versions').",
                e,
            )
        }
        val actual = sha256(tmp)
        if (actual != expectedSha256) {
            throw GradleException("SHA-256 mismatch for $url: manifest says $expectedSha256, downloaded $actual")
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    } finally {
        if (tmp.exists()) tmp.delete()
    }
}

fun findExecutable(
    root: File,
    name: String,
): File {
    val exe =
        root.walkTopDown().filter { it.isFile && it.name == name }.minByOrNull { it.path.length }
            ?: throw GradleException("$name not found under $root")
    try {
        exe.setExecutable(true, false)
    } catch (_: Exception) {
        // non-POSIX or read-only fs: the run fails loudly later if it matters
    }
    return exe
}

fun defaultDataDir(): String {
    if (platform == "x86_64-windows") {
        // %APPDATA%\stt-app (roadmap item 49), the directory the desktop app also uses.
        val appData = System.getenv("APPDATA")
        val base =
            if (!appData.isNullOrEmpty()) {
                appData
            } else {
                File(System.getenv("USERPROFILE") ?: "", "AppData\\Roaming").absolutePath
            }
        return "$base\\stt-app"
    }
    if (platform?.endsWith("-darwin") == true) {
        return (System.getenv("HOME") ?: "") + "/Library/Application Support/stt-app"
    }
    val xdg = System.getenv("XDG_DATA_HOME")
    val home = System.getenv("HOME")
    val base = if (!xdg.isNullOrEmpty()) xdg else (home ?: "") + "/.local/share"
    return "$base/stt-app"
}

val downloads = manifest["downloads"] as Map<*, *>
val whisperCliEntry = (downloads["whisper-cli"] as Map<*, *>)[platform] as Map<*, *>?
val ffmpegEntry = (downloads["ffmpeg"] as Map<*, *>)[platform] as Map<*, *>?
val models = manifest["models"] as Map<*, *>

// prepareRuntime writes this; the run, dev and e2e tasks read it at execution time.
val runtimeBinDirs = mutableListOf<File>()

// Downloads, verifies and unpacks one tool and returns its executable. Archives are
// .tar.gz (whisper-cli; ffmpeg on Apple Silicon) or .jar (ffmpeg on Linux and Intel macOS, from
// Maven Central, a zip).
fun prepareTool(
    label: String,
    entry: Map<*, *>,
    exeName: String,
): File {
    val url = entry["url"] as String
    val sha = entry["sha256"] as String
    val archiveName = URI(url).path.substringAfterLast('/')
    val archive = File(sttCache, "dl/$label/$platform/${sha.take(12)}-$archiveName")
    downloadVerified(url, sha, archive)
    val extractDir = File(sttCache, "tools/$label/$platform/$sha")
    // Written after a complete unpack; the number changes with the unpack method, so a
    // directory from an older method or an interrupted run is unpacked again.
    val unpacked = File(extractDir, ".stt-unpacked-2")
    if (!unpacked.isFile) {
        extractDir.deleteRecursively()
        extractDir.mkdirs()
        if (archiveName.endsWith(".jar") || archiveName.endsWith(".zip")) {
            project.copy {
                into(extractDir)
                from(project.zipTree(archive))
            }
        } else {
            // The system tar keeps the archive's symlinks (libwhisper.so.1 -> libwhisper.so.1.<version>);
            // Gradle's tarTree copy turns them into empty files, which the loader rejects.
            providers
                .exec { commandLine("tar", "-xzf", archive.absolutePath, "-C", extractDir.absolutePath) }
                .result
                .get()
                .assertNormalExitValue()
        }
        unpacked.writeText("")
    }
    return findExecutable(extractDir, exeName)
}

// bytedeco's Linux libav* libraries carry no RUNPATH of their own, so the libraries they load
// (libva, libdrm, also bundled) are found only through LD_LIBRARY_PATH. The generated wrappers,
// first on PATH, set it for one tool and exec the real binary. The extract directory is never on
// PATH itself, so every executable an archive ships needs its own wrapper.
// (macOS needs no wrapper: Apple Silicon's ffmpeg is one binary linking only system libraries, and
// Intel's bytedeco dylibs resolve through @rpath = @loader_path.)
fun linuxLibraryPathWrapper(tools: List<File>): File {
    val wrapperDir = File(tools.first().parentFile, "stt-bin")
    wrapperDir.mkdirs()
    for (tool in tools) {
        val libDir = tool.parentFile.absolutePath
        val wrapper = File(wrapperDir, tool.name)
        wrapper.writeText(
            "#!/bin/sh\n" +
                "# Generated by ./gradlew prepareRuntime (roadmap item 33): see linuxLibraryPathWrapper in build.gradle.kts.\n" +
                "LD_LIBRARY_PATH='$libDir'\${LD_LIBRARY_PATH:+:\$LD_LIBRARY_PATH} exec '$libDir/${tool.name}' \"\$@\"\n",
        )
        wrapper.setExecutable(true, false)
    }
    return wrapperDir
}

// The cache file for a versions.json asset: <dir>/<sha256-prefix>-<URL file name>.
fun assetCacheFile(
    dir: String,
    entry: Map<*, *>,
): File {
    val sha = entry["sha256"] as String
    val fileName = URI(entry["url"] as String).path.substringAfterLast('/')
    return File(sttCache, "$dir/${sha.take(12)}-$fileName")
}

fun modelCacheFile(key: String): File = assetCacheFile("models", models[key] as Map<*, *>)

fun prepareModel(key: String) {
    val entry = models[key] as Map<*, *>
    downloadVerified(entry["url"] as String, entry["sha256"] as String, modelCacheFile(key))
}

tasks.register("prepareRuntime") {
    group = "build"
    description = "Download, sha256-verify and unpack the runtime tools and models from versions.json into the Gradle user home"
    doLast {
        for ((label, entry) in listOf("whisper-cli" to whisperCliEntry, "ffmpeg" to ffmpegEntry)) {
            if (entry == null) {
                throw GradleException(
                    "versions.json has no $label download for $platform " +
                        "(supported: ${supportedPlatforms.joinToString()})",
                )
            }
            val exe = prepareTool(label, entry, platformExecutable(label))
            // An archive can ship more than one executable: Linux's bytedeco ffmpeg jar carries
            // ffmpeg and ffprobe. Nothing runs ffprobe (the shipped ffmpeg does not have it), so
            // only ffmpeg is resolved. Gradle's zip copy drops the executable bit, so
            // findExecutable restores it; the darwin tar.gz keeps its mode.
            val executables = listOf(findExecutable(exe.parentFile, exe.name))
            val binDir =
                if (label == "ffmpeg" && requirePlatform().endsWith("-linux")) {
                    linuxLibraryPathWrapper(executables)
                } else {
                    exe.parentFile
                }
            runtimeBinDirs.add(binDir.absoluteFile)
        }
        prepareModel("whisper")
        prepareModel("speaker")
    }
}

val backendInstallDist = gradle.includedBuild("backend").task(":installDist")
val backendMain =
    rootProject.file(
        if (platform == "x86_64-windows") {
            "backend/build/install/stt-backend/bin/stt-backend.bat"
        } else {
            "backend/build/install/stt-backend/bin/stt-backend"
        },
    )
val jdkMajor = (manifest["jdk"] as String).substringBefore('.')
// Resolved lazily at execution: the current JVM when it is the pinned JDK, else
// foojay downloads it (the resolver is root-only, from settings.gradle.kts).
val runtimeJavaHome =
    javaToolchains
        .launcherFor { languageVersion.set(JavaLanguageVersion.of(jdkMajor)) }
        .map { it.metadata.installationPath.asFile.absolutePath }

// The node-gradle plugin's install location, read by frontend/build.gradle.kts: node/pnpm live
// under $GRADLE_USER_HOME/stt-app/node, shared across clones. Roadmap item 97: the path is built
// once here, so the PATH this build hands the app and the frontend's node.workDir cannot drift.
val sttNodeHome = File(sttCache, "node")
extra["sttNodeHome"] = sttNodeHome

fun nodeInstallDir(): File = sttNodeHome

fun appEnv(): Map<String, String> =
    mapOf(
        // The managed tools on PATH (ADR 0047), then node/pnpm from the Gradle-managed
        // install, so the Vite server and the backend runner use the pinned versions.
        "PATH" to
            (
                runtimeBinDirs.map { it.absolutePath } +
                    listOf(
                        (if (platform == "x86_64-windows") pnpmHome else File(pnpmHome, "bin")).absolutePath,
                        nodeBinDir.absolutePath,
                    ) + System.getenv("PATH")
            ).joinToString(File.pathSeparator),
        "JAVA_HOME" to runtimeJavaHome.get(),
        // Gradle 9's HTML test report writes one directory per test name, and names like "0°, 20°"
        // or "O(n³)" fail to encode under a POSIX locale: devenv.nix and flake.nix set the same for
        // the same reason, and this no-Nix path needs it too. LC_CTYPE sets the charset only.
        "LC_CTYPE" to (System.getenv("LC_CTYPE") ?: if (platform?.endsWith("-darwin") == true) "UTF-8" else "C.UTF-8"),
        // The model defaults are the paths the cache *will* hold after prepareRuntime
        // (which both tasks depend on), not a value only set during its execution.
        "STT_WHISPER_MODEL" to (System.getenv("STT_WHISPER_MODEL") ?: modelCacheFile("whisper").absolutePath),
        "STT_SPEAKER_MODEL" to (System.getenv("STT_SPEAKER_MODEL") ?: modelCacheFile("speaker").absolutePath),
        "STT_DATA_DIR" to (System.getenv("STT_DATA_DIR") ?: defaultDataDir()),
        "STT_STATIC_DIR" to (System.getenv("STT_STATIC_DIR") ?: rootProject.file("frontend/dist").absolutePath),
    )

// node's own names, translated here and nowhere else (roadmap item 90): the platform is a Nix
// system name, the node download uses Node's `<os>-<arch>` names (`win-x64` for Windows).
fun nodePlatform(): String =
    when (platform) {
        "x86_64-linux" -> "linux-x64"
        "x86_64-windows" -> "win-x64"
        "aarch64-darwin" -> "darwin-arm64"
        else -> "unsupported"
    }

tasks.register<Exec>("dev") {
    group = "run"
    description =
        "Dev mode for the Gradle bootstrap (roadmap item 33): the Vite dev server with hot module reload and the backend through item 34's dev-run.sh (rebuild and restart on source change)"
    dependsOn("prepareRuntime", ":frontend:pnpmInstall")
    doFirst {
        // appEnv() plus the runner's hook: item 34's dev-run.sh rebuilds with the
        // repo's wrapper (DEV_RUN_GRADLE), not a bare `gradle`.
        applyAppEnv(this as Exec)
        environment("DEV_RUN_GRADLE", rootProject.file("gradlew").absolutePath)
        workingDir = rootProject.projectDir
        setCommandLine(rootProject.file("dev.sh").absolutePath)
    }
}

tasks.register<Exec>("run") {
    group = "run"
    description =
        "Build backend + frontend, fetch the runtime tools and models, and start the app on http://localhost:8080 (roadmap item 33)"
    dependsOn("prepareRuntime", backendInstallDist, ":frontend:frontendBuild")
    doFirst {
        applyAppEnv(this as Exec)
        // A .bat is not a Win32 executable; cmd runs it, as the installDist launcher expects.
        setCommandLine(
            if (platform == "x86_64-windows") {
                listOf("cmd", "/c", backendMain.absolutePath)
            } else {
                listOf(backendMain.absolutePath)
            },
        )
    }
}

// The backend's environment, shared by `run` and `dev`: the managed tools come first
// on PATH (ADR 0047), and a user-set STT_* wins, otherwise the default comes from
// versions.json/the manifest (like the packaged wrapper's --set-default).
fun applyAppEnv(task: Exec) = appEnv().forEach { (k, v) -> task.environment(k, requireNotNull(v)) }

// ---- e2e: the item-21 Playwright suite without Nix (roadmap item 33, discovered) ----
// Gradle provides what the devenv otherwise sets: the pinned fixtures, the managed
// tools on PATH, the browsers and the backend command. A user-set variable wins.
val e2eDir = rootProject.file("e2e")
// The Node this build downloads: appEnv puts its directory first on the tasks' PATH, and the e2e
// tasks start it by this absolute path (roadmap item 79, review finding 1). Gradle's Exec resolves
// a program on the *Gradle process's* PATH, never on the task's environment, so a bare `node` needs
// Node installed on the host — which the no-Nix path promises it does not.
val nodeBinDir =
    File(nodeInstallDir(), "nodejs/node-v${manifest["node"]}-${nodePlatform()}")
        .let { if (platform == "x86_64-windows") it else File(it, "bin") }
val nodeExe = File(nodeBinDir, if (platform == "x86_64-windows") "node.exe" else "node")

// npm's global bin on Windows is the prefix itself, so pnpm sits in the version directory there and
// in its `bin/` on POSIX (the same layout node-gradle's own VariantComputer computes).
val pnpmHome = File(nodeInstallDir(), "pnpm/pnpm-v${manifest["pnpm"]}")
val pnpmExe =
    File(
        if (platform == "x86_64-windows") pnpmHome else File(pnpmHome, "bin"),
        if (platform == "x86_64-windows") "pnpm.cmd" else "pnpm",
    )
val fixtures = manifest["fixtures"] as Map<*, *>

// The e2e tasks run pnpm through `e2e/run.ts` (roadmap item 79): Gradle passes the managed pnpm's
// path in STT_E2E_PNPM and the launcher fails with the `e2eInstall` command when it is missing, on
// every platform. Windows thus reaches the same tasks; its `.cmd` shim starts under the launcher's
// shell. `gradlew.bat e2e` needs no POSIX-only guard any more.

val jfkWavFile = assetCacheFile("fixtures", fixtures["jfkWav"] as Map<*, *>)
val tinyModelFile = modelCacheFile("whisperTinyEn")
// Playwright's own browser download, shared across clones like the other tools.
val playwrightBrowsers = System.getenv("PLAYWRIGHT_BROWSERS_PATH") ?: File(sttCache, "ms-playwright").absolutePath

// The launcher (e2e/run.ts) checks the managed pnpm and runs it; a missing install is one line,
// not a CreateProcess failure (roadmap item 79). A user-set path wins, like every other setting.
fun applyPnpmEnv(task: Exec) {
    task.environment("STT_E2E_PNPM", System.getenv("STT_E2E_PNPM") ?: pnpmExe.absolutePath)
}

// The pinned test fixtures from versions.json (item 33); the devenv exports the same two.
// A user-set value wins, so a branch-only fixture can be passed explicitly.
fun applyFixtureEnv(task: Exec) {
    task.environment("TEST_JFK_WAV", System.getenv("TEST_JFK_WAV") ?: jfkWavFile.absolutePath)
    task.environment("TEST_WHISPER_TINY_EN_MODEL", System.getenv("TEST_WHISPER_TINY_EN_MODEL") ?: tinyModelFile.absolutePath)
}

// The suite's environment: the app's (managed tools and node/pnpm on PATH, JDK 21, the
// speaker model) plus the fixtures, the browsers and the backend command.
fun applyE2eEnv(task: Exec) {
    applyAppEnv(task)
    applyPnpmEnv(task)
    task.environment("PLAYWRIGHT_BROWSERS_PATH", playwrightBrowsers)
    applyFixtureEnv(task)
    // The installed backend `run` starts, relative to the repository root (the harness's
    // working directory), so a checkout path with spaces cannot break the command line.
    task.environment("E2E_BACKEND_CMD", System.getenv("E2E_BACKEND_CMD") ?: backendMain.relativeTo(rootProject.projectDir).path)
    task.workingDir = e2eDir
}

tasks.register("prepareE2eFixtures") {
    group = "verification"
    description =
        "Download and sha256-verify the e2e fixtures from versions.json (jfk.wav, the tiny whisper model) into the Gradle user home"
    doLast {
        for ((entry, target) in listOf(fixtures["jfkWav"] to jfkWavFile, models["whisperTinyEn"] to tinyModelFile)) {
            entry as Map<*, *>
            downloadVerified(entry["url"] as String, entry["sha256"] as String, target)
        }
    }
}

tasks.register<Exec>("e2eInstall") {
    group = "verification"
    description = "Install the e2e package's dependencies (frozen lockfile) with the managed pnpm"
    dependsOn(":frontend:pnpmSetup")
    doFirst {
        applyE2eEnv(this as Exec)
        setCommandLine(nodeExe.absolutePath, "run.ts", "install", "--frozen-lockfile")
    }
}

tasks.register<Exec>("e2eBrowsers") {
    group = "verification"
    description = "Download the Chromium the e2e package's Playwright expects into the Gradle user home"
    dependsOn("e2eInstall")
    // A user-set PLAYWRIGHT_BROWSERS_PATH (the devenv's read-only Nix browser farm) is used as is.
    onlyIf { System.getenv("PLAYWRIGHT_BROWSERS_PATH") == null }
    doFirst {
        applyE2eEnv(this as Exec)
        setCommandLine(nodeExe.absolutePath, "run.ts", "exec", "playwright", "install", "chromium")
    }
}

// Chromium's Linux system libraries come from apt and need root, and a Gradle daemon has
// no terminal for a sudo prompt. So as root (containers, CI) this installs them; as anyone
// else it only checks (Playwright's --dry-run simulates the apt install, no root needed)
// and fails with the sudo line for the missing packages. macOS needs none.
val runningAsRoot by lazy {
    providers
        .exec { commandLine("id", "-u") }
        .standardOutput.asText
        .get()
        .trim() == "0"
}

tasks.register<Exec>("e2eSystemDeps") {
    group = "verification"
    description =
        "Linux: install Chromium's system libraries for the e2e suite when run as root; otherwise check them and print the sudo apt-get line for the missing ones"
    dependsOn("e2eInstall")
    onlyIf { platform?.endsWith("-linux") == true }
    val dryRunOutput = ByteArrayOutputStream()
    doFirst {
        applyE2eEnv(this as Exec)
        if (runningAsRoot) {
            // Gradle gives the process no terminal, so apt's debconf must not ask anything.
            environment("DEBIAN_FRONTEND", System.getenv("DEBIAN_FRONTEND") ?: "noninteractive")
            setCommandLine(nodeExe.absolutePath, "run.ts", "exec", "playwright", "install-deps", "chromium")
        } else {
            setCommandLine(nodeExe.absolutePath, "run.ts", "exec", "playwright", "install-deps", "--dry-run", "chromium")
            standardOutput = dryRunOutput
            isIgnoreExitValue = true
        }
    }
    doLast {
        if (runningAsRoot) return@doLast
        val report = dryRunOutput.toString()
        // Playwright prints "Missing system dependencies (N):" and one indented package per line.
        val missing =
            report
                .lines()
                .dropWhile { !it.startsWith("Missing system dependencies") }
                .drop(1)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        when {
            missing.isNotEmpty() -> {
                throw GradleException(
                    "Chromium's system libraries are missing (${missing.size} packages). Install them, then run ./gradlew e2e:\n\n" +
                        "    sudo apt-get update && sudo apt-get install -y --no-install-recommends ${missing.joinToString(" ")}\n",
                )
            }

            executionResult.get().exitValue == 0 -> {
                println(report.trim())
            }

            else -> {
                println(report.trim())
                throw GradleException(
                    "playwright install-deps --dry-run failed with exit code ${executionResult.get().exitValue}; its output is above.",
                )
            }
        }
    }
}

// Roadmap item 84: the journey's UI is rebuilt when the digest of its build inputs differs from
// the one stored beside frontend/dist, and reused when it matches — the same decision a direct
// Playwright run makes in global-setup.ts, from the same code (e2e/ensure-ui.ts, e2e/lib/ui-dist.ts).
tasks.register<Exec>("e2eFrontend") {
    group = "verification"
    description =
        "Build the frontend for the e2e journey when its sources, configs, lockfile or the docs/api examples it imports changed since the last build (a stored digest decides), reusing dist when they did not"
    dependsOn(":frontend:pnpmInstall")
    doFirst {
        applyE2eEnv(this as Exec)
        setCommandLine(nodeExe.absolutePath, "ensure-ui.ts")
    }
}

tasks.register<Exec>("e2e") {
    group = "verification"
    description =
        "Run the item-21 e2e suite against the built app with the Gradle-managed tools, fixtures and browsers (Chromium's system libraries: ./gradlew e2eSystemDeps)"
    dependsOn("prepareRuntime", "prepareE2eFixtures", "e2eBrowsers", backendInstallDist, "e2eFrontend")
    doFirst {
        applyE2eEnv(this as Exec)
        // The journey builds the backend itself unless told the run already did: this task depends
        // on installDist, so it says so and the harness skips a second, cold Gradle start.
        environment("E2E_BACKEND_INSTALLED", "1")
        setCommandLine(nodeExe.absolutePath, "run.ts", "test")
    }
}

// Whisper runs ten times slower on some of GitHub's Windows machines (docs/known-issues.md): this shows
// whether its threads are the reason (e2e/lib/whisper-threads.ts).
tasks.register<Exec>("whisperThreads") {
    group = "verification"
    description = "Time whisper on the test clip with four threads down to one, alone and beside a busy core"
    dependsOn("prepareRuntime", "prepareE2eFixtures", ":frontend:nodeSetup")
    doFirst {
        applyE2eEnv(this as Exec)
        setCommandLine(nodeExe.absolutePath, "whisper-threads.ts")
    }
}

// ---- integrationTest: the Integration-tagged backend tests without Nix (roadmap item 51) ----
// The backend's own `integrationTest` task (ADR 0021) reads the managed tools and the TEST_*
// fixtures from the environment, which the devenv exports. This wraps it so a clean checkout can
// run `./gradlew integrationTest`, exactly like `e2e`. The nested wrapper invocation is the same
// pattern `dev` uses (DEV_RUN_GRADLE) and keeps the backend a standalone build (ADR 0014).
// `-PtestFilter=<pattern>` narrows the run to matching test classes, the same Gradle `--tests`
// filter the backend task takes (roadmap item 49: one spec on a platform leg, the full suite elsewhere).
tasks.register<Exec>("integrationTest") {
    group = "verification"
    description =
        "Run the backend's Integration-tagged tests with the Gradle-managed tools, models and fixtures, without Nix (roadmap item 51)"
    // runtimeSystemDeps checks the libraries the prebuilt tools link against first, so a plain host
    // gets the actionable `sudo apt-get install …` line instead of a loader error inside a test.
    dependsOn("runtimeSystemDeps", "prepareRuntime", "prepareE2eFixtures")
    doFirst {
        applyAppEnv(this as Exec)
        applyFixtureEnv(this as Exec)
        workingDir = rootProject.projectDir
        // Windows has no POSIX shell to run `gradlew`: it runs `gradlew.bat`, and a .bat needs cmd
        // (roadmap item 49). The backend launcher follows the same rule in the `run` task.
        val wrapper = rootProject.file(if (platform == "x86_64-windows") "gradlew.bat" else "gradlew")
        setCommandLine(
            if (platform == "x86_64-windows") {
                listOf("cmd", "/c", wrapper.absolutePath, "-p", "backend", "integrationTest")
            } else {
                listOf(wrapper.absolutePath, "-p", "backend", "integrationTest")
            },
        )
        providers.gradleProperty("testFilter").orNull?.let { args("--tests", it) }
    }
}

// ---- tuiJourney: the TUI's end-to-end journey against the real service (roadmap item 67) ----
// The Rust pty test client/stt-tui/tests/journey.rs, which a plain `cargo test` skips, starts the
// installed service with `service` and the tiny model, uploads jfk.wav through the real `stt-tui`
// and reads its transcript back. Gradle provides what the devenv otherwise sets, as for `e2e`: the
// managed tools on PATH, the speaker model and the fixtures. `cargo` is the pinned Rust's (the
// rust-toolchain action in CI, the devenv locally); a user-set STT_JOURNEY_SERVICE wins.
// The Gradle-managed tools are generic-Linux binaries (bytedeco's ffmpeg, whisper-cli): a NixOS
// host's stub-ld refuses to exec them, which README documents for `./gradlew e2e`. The journey
// starts a real service that runs those tools, so a host that cannot run them gets the tools on
// PATH instead (the devenv's, as the packaged app uses there); CI's Ubuntu runners can run the
// managed ones and keep the pinned set.
fun managedToolsRun(): Boolean {
    val name = if (platform == "x86_64-windows") "ffmpeg.exe" else "ffmpeg"
    val ffmpeg = runtimeBinDirs.map { File(it, name) }.firstOrNull { it.isFile } ?: return false
    return try {
        val probe = ProcessBuilder(ffmpeg.absolutePath, "-version").redirectErrorStream(true).start()
        probe.inputStream.readAllBytes()
        probe.waitFor(10, TimeUnit.SECONDS) && probe.exitValue() == 0
    } catch (_: Exception) {
        false
    }
}

// Whether `name` is an executable on this host's PATH - both tools must be there before the journey
// replaces the managed set with it.
fun exeOnPath(name: String): Boolean =
    (System.getenv("PATH") ?: "")
        .split(File.pathSeparator)
        .filter { it.isNotBlank() }
        .any { dir -> File(dir, name).let { it.isFile && it.canExecute() } }

tasks.register<Exec>("tuiJourney") {
    group = "verification"
    description =
        "Run the TUI's end-to-end journey (roadmap item 67) against the installed service with the Gradle-managed tools, models and fixtures (or the tools on PATH where those cannot run, as on NixOS)"
    dependsOn("prepareRuntime", "prepareE2eFixtures", backendInstallDist)
    doFirst {
        applyAppEnv(this as Exec)
        applyFixtureEnv(this as Exec)
        val suffix = if (platform == "x86_64-windows") ".exe" else ""
        if (!managedToolsRun()) {
            if (exeOnPath("ffmpeg$suffix") && exeOnPath("whisper-cli$suffix")) {
                logger.lifecycle("tuiJourney: the Gradle-managed tools cannot run on this host; using the tools on PATH")
                environment("PATH", System.getenv("PATH") ?: "")
            } else {
                logger.warn(
                    "tuiJourney: the Gradle-managed tools cannot run here and PATH has no ffmpeg and whisper-cli; " +
                        "keeping the managed tools",
                )
            }
        }
        environment("STT_JOURNEY_SERVICE", System.getenv("STT_JOURNEY_SERVICE") ?: backendMain.absolutePath)
        workingDir = rootProject.file("client")
        setCommandLine("cargo", "test", "--locked", "-p", "stt-tui", "--test", "journey", "--", "--ignored")
    }
}

// ---- runtimeSystemDeps: the prebuilt runtime tools' Linux system libraries (roadmap item 51) ----
// whisper-cli and ffmpeg link against system libraries that Nix, devenv and the Docker image bring
// themselves, but a plain Linux host must install. This list is their single owner: README § "Gradle
// without Nix" points here and CI runs this task, so the two cannot drift. The shape is
// e2eSystemDeps's for Chromium's libraries — as root it installs them, as anyone else it only
// checks and, when something is missing, fails with the exact `sudo apt-get install …` line, since
// a Gradle-spawned process has no terminal for a password prompt.
val runtimeSystemLibraries =
    listOf(
        "libgomp1", // whisper-cli
        "libvulkan1", // whisper-cli: the Vulkan loader, needed even without a GPU
        "libstdc++6", // whisper-cli
        "libasound2t64", // ffmpeg (libasound2 before Ubuntu 24.04 / Debian 13)
        "libpulse0",
        "libxcb1",
        "libxcb-shm0",
        "libudev1",
    )

/** Whether [name] is missing, or null when this machine has no dpkg to ask (not Debian/Ubuntu). */
fun debianPackageMissing(name: String): Boolean? =
    try {
        providers
            .exec {
                commandLine("dpkg-query", "-s", name)
                isIgnoreExitValue = true
            }.result
            .get()
            .exitValue != 0
    } catch (_: Exception) {
        null
    }

tasks.register("runtimeSystemDeps") {
    group = "build"
    description =
        "Linux: as root, install the system libraries the prebuilt whisper-cli and ffmpeg link against; otherwise check them and print the apt-get line for the missing ones"
    onlyIf { platform?.endsWith("-linux") == true }
    doLast {
        if (runningAsRoot) {
            val commands =
                listOf(
                    listOf("apt-get", "update"),
                    listOf("apt-get", "install", "-y", "--no-install-recommends") + runtimeSystemLibraries,
                )
            for (command in commands) {
                providers
                    .exec {
                        commandLine(command)
                        environment("DEBIAN_FRONTEND", System.getenv("DEBIAN_FRONTEND") ?: "noninteractive")
                    }.result
                    .get()
                    .assertNormalExitValue()
            }
            logger.lifecycle("runtimeSystemDeps: installed ${runtimeSystemLibraries.joinToString(" ")}")
            return@doLast
        }
        val statuses = runtimeSystemLibraries.map { it to debianPackageMissing(it) }
        val missing = statuses.filter { it.second == true }.map { it.first }
        when {
            statuses.all { it.second == null } -> {
                logger.warn(
                    "runtimeSystemDeps cannot check the system libraries (no dpkg on this distribution). " +
                        "whisper-cli and ffmpeg are linked against: ${runtimeSystemLibraries.joinToString(" ")}",
                )
            }

            missing.isEmpty() -> {
                logger.lifecycle("runtimeSystemDeps: all system libraries are installed.")
            }

            else -> {
                throw GradleException(
                    "The prebuilt whisper-cli and ffmpeg need ${missing.size} system libraries this machine has not installed. " +
                        "Install them, then run the command again:\n\n" +
                        "    sudo apt-get update && sudo apt-get install -y --no-install-recommends ${missing.joinToString(" ")}\n",
                )
            }
        }
    }
}
