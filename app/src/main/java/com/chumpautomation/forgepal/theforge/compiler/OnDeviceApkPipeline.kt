package com.chumpautomation.forgepal.theforge.compiler

import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import com.android.tools.r8.CompilationMode
import com.android.tools.r8.D8
import com.android.tools.r8.D8Command
import com.android.tools.r8.OutputMode
import com.chumpautomation.forgepal.theforge.orchestrator.CompilerDiagnosticParser
import com.chumpautomation.forgepal.theforge.orchestrator.SigningMode
import dalvik.system.DexClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit

data class ProcessExecutionResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)

fun interface ProcessRunner {
    fun run(command: List<String>, env: Map<String, String>, workingDir: File): ProcessExecutionResult
}

fun interface KotlinJavaCompilerAdapter {
    fun compile(
        kotlinFiles: List<File>,
        javaFiles: List<File>,
        classpathJars: List<File>,
        classesOutDir: File,
        request: CompilerBuildRequest,
    ): ProcessExecutionResult
}

fun interface D8RunnerAdapter {
    fun dex(
        classesDir: File,
        dexOutDir: File,
        androidJar: File?,
        minSdk: Int,
    ): ProcessExecutionResult
}

class OnDeviceApkPipeline(
    private val toolchainManager: CompilerToolchainManager,
    private val releaseKeystoreStore: ReleaseKeystoreStore,
    private val keysDir: File,
    private val tmpParentDir: File,
    private val processRunner: ProcessRunner = defaultProcessRunner(),
    private val kotlinJavaCompiler: KotlinJavaCompilerAdapter? = null,
    private val d8Runner: D8RunnerAdapter? = null,
) {
    suspend fun execute(
        request: CompilerBuildRequest,
        nativeLibDir: File,
        onProgress: (stageIndex: Int, totalStages: Int, stageName: String, message: String) -> Unit,
        onLogLine: (line: String, isError: Boolean) -> Unit,
    ): CompilerBuildResult = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val safeBuildId = request.buildId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "build" }
        val buildDir = File(tmpParentDir, safeBuildId)
        val workspaceDir = File(request.workspaceDir)
        val logBuffer = StringBuilder()

        fun log(line: String, isError: Boolean = false) {
            if (line.isBlank()) return
            logBuffer.appendLine(line)
            onLogLine(line, isError)
        }

        fun fail(exitCode: Int, summary: String): CompilerBuildResult {
            val raw = logBuffer.toString()
            val diags = CompilerDiagnosticParser.parse(raw.ifBlank { summary }, workspaceDir)
            return CompilerBuildResult(
                buildId = request.buildId,
                success = false,
                exitCode = exitCode,
                errorSummary = summary,
                rawLog = raw,
                diagnostics = diags,
                durationMs = System.currentTimeMillis() - startedAt,
            )
        }

        var dclClassLoader: DexClassLoader? = null

        try {
            if (buildDir.exists()) buildDir.deleteRecursively()
            buildDir.mkdirs()

            val env = mapOf("LD_LIBRARY_PATH" to nativeLibDir.absolutePath)
            val aapt2Exe = File(nativeLibDir, CompilerToolchainManager.LIB_AAPT2)
            val zipalignExe = File(nativeLibDir, CompilerToolchainManager.LIB_ZIPALIGN)
            if (!aapt2Exe.isFile || !zipalignExe.isFile) {
                return@withContext fail(
                    -1,
                    "Native ARM64 compiler binaries (libaapt2.so / libzipalign.so) are missing from ${nativeLibDir.absolutePath}.",
                )
            }

            val manifestFile = File(workspaceDir, "app/src/main/AndroidManifest.xml")
            if (!manifestFile.isFile) {
                return@withContext fail(-1, "Missing app/src/main/AndroidManifest.xml in workspace.")
            }

            val resDir = File(workspaceDir, "app/src/main/res")
            val assetsDir = File(workspaceDir, "app/src/main/assets").takeIf { it.isDirectory }
            val toolchainRoot = toolchainManager.toolchainRootDir()
            val androidJar = File(toolchainRoot, "sdk/android.jar")
            val compiledResZip = File(buildDir, "compiled_res.zip")
            val rJavaDir = File(buildDir, "gen").apply { mkdirs() }
            val baseApk = File(buildDir, "base.apk")
            val classesDir = File(buildDir, "classes").apply { mkdirs() }
            val dexOutDir = File(buildDir, "dex").apply { mkdirs() }
            val unalignedApk = File(buildDir, "unaligned.apk")
            val alignedApk = File(buildDir, "aligned.apk")
            val outputApk = File(request.outputApkPath).apply { parentFile?.mkdirs() }

            // === Stage 1: aapt2 compile + link (0–25%) ===
            onProgress(1, TOTAL_STAGES, "aapt2", "Compiling Android resources...")
            if (resDir.isDirectory) {
                val compileCmd = listOf(
                    aapt2Exe.absolutePath,
                    "compile",
                    "--dir",
                    resDir.absolutePath,
                    "-o",
                    compiledResZip.absolutePath,
                )
                val compRes = processRunner.run(compileCmd, env, buildDir)
                log(compRes.stdout, false)
                log(compRes.stderr, compRes.exitCode != 0)
                if (compRes.exitCode != 0) {
                    return@withContext fail(compRes.exitCode, "aapt2 compile failed (exit ${compRes.exitCode}).")
                }
            }

            onProgress(1, TOTAL_STAGES, "aapt2", "Linking resources and generating R.java...")
            val linkCmd = buildList {
                add(aapt2Exe.absolutePath)
                add("link")
                add("-o")
                add(baseApk.absolutePath)
                add("--manifest")
                add(manifestFile.absolutePath)
                if (androidJar.isFile) {
                    add("-I")
                    add(androidJar.absolutePath)
                }
                add("--java")
                add(rJavaDir.absolutePath)
                add("--min-sdk-version")
                add(request.minSdk.toString())
                add("--target-sdk-version")
                add(request.targetSdk.toString())
                add("--auto-add-overlay")
                if (compiledResZip.isFile) {
                    add(compiledResZip.absolutePath)
                }
            }
            val linkRes = processRunner.run(linkCmd, env, buildDir)
            log(linkRes.stdout, false)
            log(linkRes.stderr, linkRes.exitCode != 0)
            if (linkRes.exitCode != 0 || !baseApk.isFile) {
                return@withContext fail(linkRes.exitCode, "aapt2 link failed (exit ${linkRes.exitCode}).")
            }

            // === Stage 2: kotlinc + Compose plugin + ECJ (25–60%) ===
            onProgress(2, TOTAL_STAGES, "kotlinc", "Compiling Kotlin and Java sources...")
            val srcRoot = File(workspaceDir, "app/src/main/java")
            val kotlinFiles = if (srcRoot.isDirectory) {
                srcRoot.walkTopDown().filter { it.isFile && it.extension.equals("kt", true) }.toList()
            } else {
                emptyList()
            }
            val javaFiles = buildList {
                if (srcRoot.isDirectory) {
                    addAll(srcRoot.walkTopDown().filter { it.isFile && it.extension.equals("java", true) }.toList())
                }
                addAll(rJavaDir.walkTopDown().filter { it.isFile && it.extension.equals("java", true) }.toList())
            }
            val classpathJars = buildList {
                if (androidJar.isFile) add(androidJar)
                File(toolchainRoot, "libs").takeIf { it.isDirectory }
                    ?.listFiles { f -> f.isFile && f.extension.equals("jar", true) }
                    ?.sortedBy { it.name }
                    ?.let(::addAll)
            }

            val compileResult = if (kotlinJavaCompiler != null) {
                kotlinJavaCompiler.compile(kotlinFiles, javaFiles, classpathJars, classesDir, request)
            } else {
                val compilerDir = File(toolchainRoot, "compiler")
                val pendingDex = toolchainManager.pendingDexArtifacts()
                if (pendingDex.isNotEmpty()) {
                    pendingDex.forEachIndexed { idx, (spec, jarFile) ->
                        val dexOut = CompilerToolchainManager.dexFileFor(toolchainRoot, spec.relativePath)
                        onProgress(2, TOTAL_STAGES, "kotlinc", "Optimizing ${spec.id} (${idx + 1}/${pendingDex.size})...")
                        val bootRes = toolchainManager.bootstrapDexArtifact(
                            inputJar = jarFile,
                            outputDexJar = dexOut,
                            onShardProgress = { done, total ->
                                onProgress(2, TOTAL_STAGES, "kotlinc", "Optimizing ${spec.id}: shard $done/$total")
                            },
                        )
                        if (bootRes.isFailure) {
                            val msg = bootRes.exceptionOrNull()?.message ?: "DEX bootstrap failed for ${spec.id}"
                            log(msg, true)
                            return@withContext fail(-1, msg)
                        }
                    }
                }
                val dexJars = compilerDir.listFiles { f -> f.isFile && f.name.endsWith(".dex.jar") }
                    ?.sortedBy { it.name }
                    .orEmpty()
                if (dexJars.isEmpty()) {
                    return@withContext fail(
                        -1,
                        "Compiler DEX toolchain is not downloaded yet. Download or import the toolchain bundle first.",
                    )
                }
                // Enforce Android 14–16+ DCL read-only invariant before loading
                dexJars.forEach { if (it.canWrite()) it.setReadOnly() }
                val dexPath = dexJars.joinToString(File.pathSeparator) { it.absolutePath }
                val optDir = File(buildDir, "dex_opt").apply { mkdirs() }
                val loader = DexClassLoader(dexPath, optDir.absolutePath, null, javaClass.classLoader)
                dclClassLoader = loader
                invokeReflectiveCompilers(loader, kotlinFiles, javaFiles, classpathJars, classesDir, compilerDir, request)
            }
            log(compileResult.stdout, false)
            log(compileResult.stderr, compileResult.exitCode != 0)
            if (compileResult.exitCode != 0) {
                return@withContext fail(compileResult.exitCode, "Source compilation failed (exit ${compileResult.exitCode}).")
            }

            // === Stage 3: In-APK D8 DEXing (60–80%) ===
            onProgress(3, TOTAL_STAGES, "d8", "Converting bytecode to Dalvik DEX...")
            val dexRes = if (d8Runner != null) {
                d8Runner.dex(classesDir, dexOutDir, androidJar.takeIf { it.isFile }, request.minSdk)
            } else {
                runInApkD8(classesDir, dexOutDir, androidJar.takeIf { it.isFile }, request.minSdk)
            }
            log(dexRes.stdout, false)
            log(dexRes.stderr, dexRes.exitCode != 0)
            if (dexRes.exitCode != 0) {
                return@withContext fail(dexRes.exitCode, "D8 DEXing failed (exit ${dexRes.exitCode}).")
            }
            val dexFiles = dexOutDir.listFiles { f -> f.isFile && f.name.matches(Regex("^classes\\d*\\.dex$")) }
                ?.sortedBy { if (it.name == "classes.dex") 0 else it.name.removePrefix("classes").removeSuffix(".dex").toIntOrNull() ?: 99 }
                .orEmpty()
            if (dexFiles.isEmpty()) {
                return@withContext fail(-1, "D8 completed without emitting classes.dex.")
            }

            // === Stage 4: Package (STORED resources.arsc) + libzipalign.so (80–92%) ===
            onProgress(4, TOTAL_STAGES, "zipalign", "Packaging APK and running 4-byte zipalign...")
            ApkZipPackager.packageApk(
                baseApk = baseApk,
                dexFiles = dexFiles,
                assetsDir = assetsDir,
                outputUnalignedApk = unalignedApk,
            )
            val alignCmd = listOf(
                zipalignExe.absolutePath,
                "-p",
                "-f",
                "4",
                unalignedApk.absolutePath,
                alignedApk.absolutePath,
            )
            val alignRes = processRunner.run(alignCmd, env, buildDir)
            log(alignRes.stdout, false)
            log(alignRes.stderr, alignRes.exitCode != 0)
            if (alignRes.exitCode != 0 || !alignedApk.isFile) {
                return@withContext fail(alignRes.exitCode, "zipalign failed (exit ${alignRes.exitCode}).")
            }

            // === Stage 5: ApkSigner (v1/v2/v3) + ApkVerifier (92–100%) ===
            onProgress(5, TOTAL_STAGES, "apksigner", "Signing and verifying APK (v1/v2/v3)...")
            val ksMaterial = when (request.signingMode) {
                SigningMode.DEBUG_AUTO -> DebugKeystoreGenerator.ensureDebugKeystore(keysDir)
                SigningMode.RELEASE_USER_KEYSTORE -> releaseKeystoreStore.loadKeystoreMaterial()
                    ?: return@withContext fail(
                        -1,
                        "Release keystore is not configured. Import a .p12/.jks keystore or switch to Debug Auto-Sign.",
                    )
            }
            signAndVerifyApk(alignedApk, outputApk, ksMaterial, request.minSdk)
            log("BUILD SUCCESSFUL: Signed & verified ${outputApk.name} (${outputApk.length()} bytes)")

            CompilerBuildResult(
                buildId = request.buildId,
                success = true,
                exitCode = 0,
                apkPath = outputApk.absolutePath,
                rawLog = logBuffer.toString(),
                durationMs = System.currentTimeMillis() - startedAt,
            )
        } catch (t: Throwable) {
            log("Pipeline exception: ${t.message ?: t.javaClass.simpleName}", true)
            fail(-1, t.message ?: t.javaClass.simpleName)
        } finally {
            dclClassLoader = null
            runCatching {
                if (buildDir.exists()) buildDir.deleteRecursively()
            }
            System.gc()
        }
    }

    private fun invokeReflectiveCompilers(
        loader: ClassLoader,
        kotlinFiles: List<File>,
        javaFiles: List<File>,
        classpathJars: List<File>,
        classesOutDir: File,
        compilerDir: File,
        request: CompilerBuildRequest,
    ): ProcessExecutionResult {
        val outBuf = ByteArrayOutputStream()
        val errBuf = ByteArrayOutputStream()
        val cpString = classpathJars.joinToString(File.pathSeparator) { it.absolutePath }

        if (kotlinFiles.isNotEmpty()) {
            val k2Class = loader.loadClass("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler")
            val compilerInstance = k2Class.getDeclaredConstructor().newInstance()
            val args = buildList {
                add("-no-stdlib")
                add("-no-reflect")
                add("-jvm-target")
                add("17")
                if (cpString.isNotBlank()) {
                    add("-classpath")
                    add(cpString)
                }
                add("-d")
                add(classesOutDir.absolutePath)
                if (request.composeEnabled) {
                    val composePlugin = compilerDir.listFiles { f ->
                        f.isFile && f.name.contains("compose-compiler-plugin") && f.name.endsWith(".jar")
                    }?.firstOrNull()
                    if (composePlugin != null) {
                        add("-Xplugin=${composePlugin.absolutePath}")
                    }
                }
                kotlinFiles.forEach { add(it.absolutePath) }
                javaFiles.forEach { add(it.absolutePath) }
            }.toTypedArray()
            val execMethod = k2Class.getMethod("exec", PrintStream::class.java, Array<String>::class.java)
            val exitEnum = execMethod.invoke(compilerInstance, PrintStream(errBuf, true, "UTF-8"), args)
            val code = runCatching {
                exitEnum?.javaClass?.getMethod("getCode")?.invoke(exitEnum) as? Int
            }.getOrNull() ?: if (exitEnum?.toString() == "OK") 0 else 1
            if (code != 0) {
                return ProcessExecutionResult(code, outBuf.toString("UTF-8"), errBuf.toString("UTF-8"))
            }
        }

        if (javaFiles.isNotEmpty()) {
            val ecjClass = loader.loadClass("org.eclipse.jdt.internal.compiler.batch.Main")
            val ecjCtor = ecjClass.getConstructor(java.io.PrintWriter::class.java, java.io.PrintWriter::class.java, Boolean::class.javaPrimitiveType)
            val outWriter = java.io.PrintWriter(outBuf, true)
            val errWriter = java.io.PrintWriter(errBuf, true)
            val ecjMain = ecjCtor.newInstance(outWriter, errWriter, false)
            val ecjArgs = buildList {
                add("-17")
                add("-nowarn")
                add("-d")
                add(classesOutDir.absolutePath)
                val fullCp = buildList {
                    if (classesOutDir.isDirectory) add(classesOutDir.absolutePath)
                    classpathJars.forEach { add(it.absolutePath) }
                }.joinToString(File.pathSeparator)
                if (fullCp.isNotBlank()) {
                    add("-cp")
                    add(fullCp)
                }
                javaFiles.forEach { add(it.absolutePath) }
            }.toTypedArray()
            val compileOk = ecjClass.getMethod("compile", Array<String>::class.java).invoke(ecjMain, ecjArgs) as? Boolean ?: false
            if (!compileOk) {
                return ProcessExecutionResult(1, outBuf.toString("UTF-8"), errBuf.toString("UTF-8"))
            }
        }

        return ProcessExecutionResult(0, outBuf.toString("UTF-8"), errBuf.toString("UTF-8"))
    }

    private fun runInApkD8(
        classesDir: File,
        dexOutDir: File,
        androidJar: File?,
        minSdk: Int,
    ): ProcessExecutionResult {
        val classFiles = classesDir.walkTopDown()
            .filter { it.isFile && it.extension.equals("class", true) }
            .map { it.toPath() }
            .toList()
        if (classFiles.isEmpty()) {
            return ProcessExecutionResult(1, "", "No .class files emitted to DEX.")
        }
        val builder = D8Command.builder()
            .addProgramFiles(classFiles)
            .setMode(CompilationMode.DEBUG)
            .setMinApiLevel(minSdk)
            .setOutput(dexOutDir.toPath(), OutputMode.DexIndexed)
        if (androidJar != null && androidJar.isFile) {
            builder.addLibraryFiles(androidJar.toPath())
        }
        D8.run(builder.build())
        return ProcessExecutionResult(0, "D8 completed (${classFiles.size} class files).", "")
    }

    @Suppress("DEPRECATION")
    private fun signAndVerifyApk(
        alignedApk: File,
        outputApk: File,
        material: KeystoreMaterial,
        minSdk: Int,
    ) {
        val ks = KeyStore.getInstance(material.storeType)
        material.keystoreFile.inputStream().use { ks.load(it, material.storePassword.toCharArray()) }
        val privateKey = ks.getKey(material.keyAlias, material.keyPassword.toCharArray()) as PrivateKey
        val chain = ks.getCertificateChain(material.keyAlias)
            ?.mapNotNull { it as? X509Certificate }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(ks.getCertificate(material.keyAlias) as X509Certificate)

        val signerConfig = ApkSigner.SignerConfig.Builder(
            material.keyAlias,
            privateKey,
            chain,
        ).build()

        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(alignedApk)
            .setOutputApk(outputApk)
            .setMinSdkVersion(minSdk)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()

        val verification = ApkVerifier.Builder(outputApk)
            .setMinCheckedPlatformVersion(minSdk)
            .build()
            .verify()
        if (!verification.isVerified) {
            val errs = verification.errors.joinToString("; ")
            throw IllegalStateException("APK signature verification failed: $errs")
        }
    }

    companion object {
        const val TOTAL_STAGES = 5

        fun defaultProcessRunner(): ProcessRunner = ProcessRunner { command, env, workingDir ->
            val pb = ProcessBuilder(command).directory(workingDir)
            pb.environment().putAll(env)
            val proc = pb.start()
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val outThread = Thread { proc.inputStream.bufferedReader().forEachLine { stdout.appendLine(it) } }
            val errThread = Thread { proc.errorStream.bufferedReader().forEachLine { stderr.appendLine(it) } }
            outThread.start()
            errThread.start()
            val finished = proc.waitFor(10L, TimeUnit.MINUTES)
            if (!finished) {
                proc.destroyForcibly()
                outThread.join(1000L)
                errThread.join(1000L)
                return@ProcessRunner ProcessExecutionResult(-1, stdout.toString(), stderr.toString() + "\nTimed out.")
            }
            outThread.join(2000L)
            errThread.join(2000L)
            ProcessExecutionResult(proc.exitValue(), stdout.toString(), stderr.toString())
        }
    }
}
