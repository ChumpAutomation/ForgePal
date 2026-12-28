package com.chumpautomation.forgepal.theforge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Permanent automated guardrail suite encoding the ForgePal multi-agent
 * & on-device compiler self-audit checklist.
 */
class ForgeSelfAuditTest {

    private fun projectRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src/main/AndroidManifest.xml").isFile) return dir
            dir = dir.parentFile
        }
        return File(".").absoluteFile
    }

    @Test
    fun audit_zeroChmodOrSetExecutableInMainSources() {
        val mainJavaDir = File(projectRoot(), "app/src/main/java")
        assertTrue("Expected app/src/main/java to exist at $mainJavaDir", mainJavaDir.isDirectory)

        val violations = mutableListOf<String>()
        val forbidden = Regex("""\bchmod\b|\.setExecutable\s*\(\s*true""")

        mainJavaDir.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .forEach { file ->
                file.readLines(Charsets.UTF_8).forEachIndexed { idx, line ->
                    if (forbidden.containsMatchIn(line)) {
                        violations += "${file.relativeTo(projectRoot())}:${idx + 1}: ${line.trim()}"
                    }
                }
            }

        assertEquals("SELinux W^X violation(s) found:\n${violations.joinToString("\n")}", emptyList<String>(), violations)
    }

    @Test
    fun audit_manifestDeclaresIsolatedCompilerLargeHeapExtractNativeLibsAndFileProvider() {
        val manifestFile = File(projectRoot(), "app/src/main/AndroidManifest.xml")
        assertTrue("Manifest missing at $manifestFile", manifestFile.isFile)
        val raw = manifestFile.readText(Charsets.UTF_8)

        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val doc = dbf.newDocumentBuilder().parse(manifestFile)

        // Permissions
        val permissions = (0 until doc.getElementsByTagName("uses-permission").length).map { i ->
            doc.getElementsByTagName("uses-permission").item(i).attributes
                .getNamedItem("android:name")?.nodeValue.orEmpty()
        }
        assertTrue(
            "Missing REQUEST_INSTALL_PACKAGES permission",
            permissions.contains("android.permission.REQUEST_INSTALL_PACKAGES"),
        )

        // Application flags
        val appAttrs = doc.getElementsByTagName("application").item(0).attributes
        assertEquals("true", appAttrs.getNamedItem("android:largeHeap")?.nodeValue)
        assertEquals("true", appAttrs.getNamedItem("android:extractNativeLibs")?.nodeValue)
        assertTrue(
            "Missing android:networkSecurityConfig on <application>",
            !appAttrs.getNamedItem("android:networkSecurityConfig")?.nodeValue.isNullOrBlank(),
        )

        // Isolated :compiler service
        val services = doc.getElementsByTagName("service")
        var foundCompilerService = false
        for (i in 0 until services.length) {
            val attrs = services.item(i).attributes
            val name = attrs.getNamedItem("android:name")?.nodeValue.orEmpty()
            if (name.endsWith("ApkCompilerService")) {
                foundCompilerService = true
                assertEquals(":compiler", attrs.getNamedItem("android:process")?.nodeValue)
                assertEquals("false", attrs.getNamedItem("android:exported")?.nodeValue)
            }
        }
        assertTrue("Missing ApkCompilerService declaration in AndroidManifest.xml", foundCompilerService)

        // FileProvider
        assertTrue("Missing androidx.core.content.FileProvider declaration", raw.contains("androidx.core.content.FileProvider"))
        assertTrue("Missing \${applicationId}.fileprovider authority", raw.contains("\${applicationId}.fileprovider"))
    }

    @Test
    fun audit_zeroPersonalSandboxReferencesInRepoSourcesAndAssets() {
        val root = projectRoot()
        val scanRoots = listOf(File(root, "app/src/main"), File(root, "app/src/test"))

        // Construct patterns dynamically via split strings so this guardrail test never embeds literal forbidden hosts.
        val forbiddenTokens = listOf(
            "sandbox-" + "server",
            "mobile-sandbox-" + "compiler",
            ".run" + ".app",
        )

        val hits = mutableListOf<String>()
        scanRoots.filter { it.isDirectory }.forEach { scanRoot ->
            scanRoot.walkTopDown()
                .filter { it.isFile }
                .forEach { file ->
                    val ext = file.extension.lowercase()
                    if (ext !in setOf("kt", "java", "xml", "json", "md", "txt", "gradle", "kts", "properties")) return@forEach
                    val text = file.readText(Charsets.UTF_8).lowercase()
                    forbiddenTokens.forEach { token ->
                        if (text.contains(token)) {
                            hits += "${file.relativeTo(root)} contains forbidden token '$token'"
                        }
                    }
                }
        }

        assertEquals("Personal sandbox leakage detected:\n${hits.joinToString("\n")}", emptyList<String>(), hits)
    }
}
