package com.chumpautomation.forgepal.theforge.compiler

import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Packages `base.apk` + compiled `classes*.dex` + `assets/` into an unaligned APK
 * while strictly preserving `ZipEntry.STORED` metadata (`method`, `size`,
 * `compressedSize`, `crc`) for `resources.arsc` and any other `STORED` entries
 * (required by Android 11–16+ package manager / resource loader).
 */
object ApkZipPackager {

    fun packageApk(
        baseApk: File,
        dexFiles: List<File>,
        assetsDir: File?,
        outputUnalignedApk: File,
    ) {
        require(baseApk.isFile) { "base.apk does not exist: ${baseApk.absolutePath}" }
        outputUnalignedApk.parentFile?.mkdirs()
        val tmpOut = File(outputUnalignedApk.parentFile, "${outputUnalignedApk.name}.tmp")
        if (tmpOut.exists()) tmpOut.delete()

        val writtenNames = mutableSetOf<String>()

        ZipOutputStream(FileOutputStream(tmpOut)).use { zos ->
            ZipFile(baseApk).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val src = entries.nextElement()
                    val name = src.name.replace('\\', '/')
                    if (src.isDirectory) continue
                    // Skip stale signatures or existing dex files replaced by newly compiled dexFiles
                    if (isLegacySignatureEntry(name)) continue
                    if (dexFiles.isNotEmpty() && isRootDexEntry(name)) continue
                    if (!writtenNames.add(name)) continue

                    val bytes = zf.getInputStream(src).use { it.readBytes() }
                    val keepStored = src.method == ZipEntry.STORED || name == "resources.arsc"
                    if (keepStored) {
                        writeStoredEntry(zos, name, bytes)
                    } else {
                        writeDeflatedEntry(zos, name, bytes)
                    }
                }
            }

            // Add classes.dex, classes2.dex, ...
            dexFiles.forEachIndexed { index, dexFile ->
                require(dexFile.isFile) { "DEX file missing: ${dexFile.absolutePath}" }
                val dexName = if (index == 0) "classes.dex" else "classes${index + 1}.dex"
                if (writtenNames.add(dexName)) {
                    writeDeflatedEntry(zos, dexName, dexFile.readBytes())
                }
            }

            // Merge assets directory entries if provided
            if (assetsDir != null && assetsDir.exists() && assetsDir.isDirectory) {
                assetsDir.walkTopDown()
                    .filter { it.isFile }
                    .sortedBy { it.relativeTo(assetsDir).invariantSeparatorsPath }
                    .forEach { file ->
                        val rel = file.relativeTo(assetsDir).invariantSeparatorsPath
                        val entryName = "assets/$rel"
                        if (writtenNames.add(entryName)) {
                            writeDeflatedEntry(zos, entryName, file.readBytes())
                        }
                    }
            }
        }

        if (outputUnalignedApk.exists()) outputUnalignedApk.delete()
        if (!tmpOut.renameTo(outputUnalignedApk)) {
            tmpOut.copyTo(outputUnalignedApk, overwrite = true)
            tmpOut.delete()
        }
    }

    private fun writeStoredEntry(zos: ZipOutputStream, name: String, bytes: ByteArray) {
        val crc = CRC32().apply { update(bytes) }.value
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun writeDeflatedEntry(zos: ZipOutputStream, name: String, bytes: ByteArray) {
        val entry = ZipEntry(name).apply {
            method = ZipEntry.DEFLATED
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun isRootDexEntry(name: String): Boolean =
        name.matches(Regex("^classes\\d*\\.dex$"))

    private fun isLegacySignatureEntry(name: String): Boolean {
        val upper = name.uppercase()
        return upper.startsWith("META-INF/") &&
            (upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC") || upper == "META-INF/MANIFEST.MF")
    }
}
