import java.io.File
import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.library")
}

android {
    namespace = "jp.nuits.echomuse.kws"
    compileSdk = 35

    defaultConfig {
        minSdk = 30
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

// Downloads the sherpa-onnx AAR + zh-en KWS model from the
// official GitHub releases and verifies SHA-256 against the
// official checksum.txt values. Runs before build so CI needs
// no workflow changes; locally it runs once and caches in
// kws/libs + assets (both gitignored except keywords.txt).
val fetchSherpaOnnx = tasks.register("fetchSherpaOnnx") {
    val aarFile = layout.projectDirectory.file("libs/sherpa-onnx.aar").asFile
    val modelDir = layout.projectDirectory.dir("src/main/assets/kws-model").asFile
    val modelFiles = listOf(
        "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx",
        "decoder-epoch-13-avg-2-chunk-16-left-64.onnx",
        "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx",
        "tokens.txt",
    )
    outputs.file(aarFile)
    outputs.files(modelFiles.map { modelDir.resolve(it) })
    doLast {
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        fun download(url: String, dest: File, expectedSha: String) {
            if (dest.exists() && sha256(dest) == expectedSha) return
            dest.parentFile.mkdirs()
            val tmp = File(dest.parentFile, dest.name + ".tmp")
            URI(url).toURL().openStream().use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            val actual = sha256(tmp)
            check(actual == expectedSha) {
                "SHA-256 mismatch for $url: $actual != $expectedSha"
            }
            tmp.renameTo(dest)
        }

        download(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar",
            aarFile,
            "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc",
        )

        if (!modelFiles.all { modelDir.resolve(it).exists() }) {
            val tarball = layout.buildDirectory.file("kws-model.tar.bz2").get().asFile
            download(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20.tar.bz2",
                tarball,
                "68447f4fbc67e70eee3a93961f36e81e98f47aef73ce7e7ca00885c6cd3616a6",
            )
            modelDir.mkdirs()
            with(project) {
                copy {
                    from(tarTree(resources.bzip2(tarball))) {
                        include(
                            modelFiles.map {
                                "sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20/$it"
                            }
                        )
                        eachFile { path = name }
                        includeEmptyDirs = false
                    }
                    into(modelDir)
                }
            }
            modelFiles.forEach { name ->
                check(modelDir.resolve(name).exists()) {
                    "model file missing after extract: $name"
                }
            }
        }

        // Verify the 夜寶 ppinyin tokens exist in this model.
        val tokens = modelDir.resolve("tokens.txt").readLines()
            .map { it.substringBefore(' ') }.toSet()
        listOf("y", "è", "b", "ǎo").forEach { tok ->
            check(tok in tokens) { "token missing from tokens.txt: $tok" }
        }
    }
}

tasks.named("preBuild") {
    dependsOn(fetchSherpaOnnx)
}

// The AAR and model assets are downloaded by fetchSherpaOnnx, so
// every task that consumes them must depend on it explicitly:
// preBuild alone does not order compile/transform/merge-assets
// after the download on a clean checkout (CI), which fails with
// missing AAR / unresolved sherpa-onnx classes.
dependencies {
    // Direct local .aar deps are not supported when building an
    // AAR (bundleDebugAar fails), so :kws only compiles against
    // it; the app modules add the same AAR at runtime.
    compileOnly(files("libs/sherpa-onnx.aar").builtBy(fetchSherpaOnnx))
}

tasks.matching {
    it.name.startsWith("merge") && it.name.endsWith("Assets")
}.configureEach {
    dependsOn(fetchSherpaOnnx)
}
