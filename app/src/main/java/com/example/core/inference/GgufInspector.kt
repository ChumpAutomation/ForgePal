package com.example.core.inference

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

sealed interface GgufInspectionResult {
    data class Valid(
        val version: Int,
        val tensorCount: Long,
        val kvCount: Long,
        val architecture: String?,
        val blockCount: Long? = null,
        val nextnPredictLayers: Long? = null,
    ) : GgufInspectionResult

    data class Invalid(
        val reason: String,
    ) : GgufInspectionResult
}

/**
 * Pure-Kotlin GGUF header validator so truncated downloads, HTML error pages,
 * and architectures absent from the bundled llama.cpp runtime are rejected
 * cleanly before entering native JNI code.
 */
object GgufInspector {
    private val MAGIC = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())
    private const val MIN_HEADER_BYTES = 24L
    private const val MAX_SCANNED_KV_ENTRIES = 256
    private const val MAX_STRING_BYTES = 1_048_576L // 1 MiB safety cap per metadata string
    private const val MAX_KEY_BYTES = 512L
    private const val MAX_ARRAY_ELEMENTS_TO_SKIP = 524_288L

    // GGUF value type IDs (llama.cpp gguf_type enum)
    private const val TYPE_UINT8 = 0
    private const val TYPE_INT8 = 1
    private const val TYPE_UINT16 = 2
    private const val TYPE_INT16 = 3
    private const val TYPE_UINT32 = 4
    private const val TYPE_INT32 = 5
    private const val TYPE_FLOAT32 = 6
    private const val TYPE_BOOL = 7
    private const val TYPE_STRING = 8
    private const val TYPE_ARRAY = 9
    private const val TYPE_UINT64 = 10
    private const val TYPE_INT64 = 11
    private const val TYPE_FLOAT64 = 12

    // Architectures verified absent from llamacpp-kotlin:0.5.3 native binaries.
    val UNSUPPORTED_ARCHITECTURES: Set<String> = setOf("lfm3")

    fun inspect(file: File): GgufInspectionResult {
        if (!file.exists() || !file.isFile) {
            return GgufInspectionResult.Invalid("GGUF model file is missing: ${file.name}")
        }
        val fileLen = file.length()
        if (fileLen < MIN_HEADER_BYTES) {
            return GgufInspectionResult.Invalid(
                "File ${file.name} is too small ($fileLen bytes) to be a valid GGUF model.",
            )
        }

        return try {
            DataInputStream(BufferedInputStream(FileInputStream(file), 8192)).use { input ->
                val magic = ByteArray(4)
                input.readFully(magic)
                if (!magic.contentEquals(MAGIC)) {
                    return GgufInspectionResult.Invalid(
                        "File ${file.name} is not a valid GGUF binary (bad header magic). Re-download the model.",
                    )
                }

                val version = readUInt32LE(input).toInt()
                if (version !in 1..3) {
                    return GgufInspectionResult.Invalid(
                        "Unsupported GGUF format version ($version) in ${file.name}.",
                    )
                }

                val tensorCount = readInt64LE(input)
                val kvCount = readInt64LE(input)
                if (tensorCount < 0L || kvCount < 0L) {
                    return GgufInspectionResult.Invalid(
                        "Corrupt GGUF header counts in ${file.name}.",
                    )
                }
                if (tensorCount == 0L) {
                    return GgufInspectionResult.Invalid(
                        "GGUF file ${file.name} contains zero tensors.",
                    )
                }

                val metadata = runCatching {
                    scanMetadata(input, kvCount, fileLen)
                }.getOrDefault(GgufHeaderMetadata())

                val archLower = metadata.architecture?.lowercase()
                if (archLower != null && archLower in UNSUPPORTED_ARCHITECTURES) {
                    return GgufInspectionResult.Invalid(
                        "Architecture '${metadata.architecture}' in ${file.name} is not supported by the bundled llama.cpp runtime (0.5.3). Use Qwen3, LFM2.5, SmolLM3, Phi-4-mini, or Gemma 4.",
                    )
                }

                if (archLower in MTP_INCOMPATIBLE_ARCHITECTURES &&
                    metadata.nextnPredictLayers != null &&
                    metadata.nextnPredictLayers > 0L
                ) {
                    return GgufInspectionResult.Invalid(
                        "${file.name} includes ${metadata.nextnPredictLayers} MTP/NextN draft layer(s), which require llama.cpp b9180+. The bundled runtime (llamacpp-kotlin 0.5.3) fails to load MTP ${metadata.architecture} files (missing blk.N.ssm_conv1d.weight). Download a non-MTP model such as Qwen3, LFM2.5, SmolLM3, or Phi-4-mini.",
                    )
                }

                GgufInspectionResult.Valid(
                    version = version,
                    tensorCount = tensorCount,
                    kvCount = kvCount,
                    architecture = metadata.architecture,
                    blockCount = metadata.blockCount,
                    nextnPredictLayers = metadata.nextnPredictLayers,
                )
            }
        } catch (_: EOFException) {
            GgufInspectionResult.Invalid(
                "GGUF file ${file.name} appears truncated. Re-download the model.",
            )
        } catch (t: Throwable) {
            GgufInspectionResult.Invalid(
                "Could not read GGUF header for ${file.name}: ${t.message ?: t.javaClass.simpleName}",
            )
        }
    }

    private data class GgufHeaderMetadata(
        val architecture: String? = null,
        val blockCount: Long? = null,
        val nextnPredictLayers: Long? = null,
    )

    // Architectures whose embedded MTP (nextn_predict_layers > 0) block fails to load in llamacpp-kotlin:0.5.3.
    private val MTP_INCOMPATIBLE_ARCHITECTURES: Set<String> = setOf("qwen35", "qwen35moe")

    private fun scanMetadata(
        input: DataInputStream,
        kvCount: Long,
        fileLen: Long,
    ): GgufHeaderMetadata {
        var architecture: String? = null
        val blockCounts = mutableMapOf<String, Long>()
        val nextnLayers = mutableMapOf<String, Long>()
        val limit = minOf(kvCount, MAX_SCANNED_KV_ENTRIES.toLong()).toInt()
        for (i in 0 until limit) {
            val keyLen = readUInt64LE(input)
            if (keyLen < 0L || keyLen > MAX_KEY_BYTES || keyLen > fileLen) break
            val keyBytes = ByteArray(keyLen.toInt())
            input.readFully(keyBytes)
            val key = String(keyBytes, Charsets.UTF_8)
            val valueType = readUInt32LE(input).toInt()

            when {
                key == "general.architecture" && valueType == TYPE_STRING -> {
                    val valLen = readUInt64LE(input)
                    if (valLen < 0L || valLen > 128L || valLen > fileLen) break
                    val valBytes = ByteArray(valLen.toInt())
                    input.readFully(valBytes)
                    architecture = String(valBytes, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
                }
                key.endsWith(".block_count") && isIntegerType(valueType) -> {
                    val value = readIntegerValue(input, valueType) ?: break
                    blockCounts[key.removeSuffix(".block_count")] = value
                }
                key.endsWith(".nextn_predict_layers") && isIntegerType(valueType) -> {
                    val value = readIntegerValue(input, valueType) ?: break
                    nextnLayers[key.removeSuffix(".nextn_predict_layers")] = value
                }
                else -> if (!skipValue(input, valueType, fileLen)) break
            }

            if (architecture != null &&
                architecture in blockCounts &&
                architecture in nextnLayers
            ) {
                break
            }
        }
        val blockCount = if (architecture != null) blockCounts[architecture] else blockCounts.values.firstOrNull()
        val nextnPredictLayers = if (architecture != null) nextnLayers[architecture] else nextnLayers.values.firstOrNull()
        return GgufHeaderMetadata(
            architecture = architecture,
            blockCount = blockCount,
            nextnPredictLayers = nextnPredictLayers,
        )
    }

    private fun isIntegerType(valueType: Int): Boolean = when (valueType) {
        TYPE_UINT8, TYPE_INT8, TYPE_UINT16, TYPE_INT16, TYPE_UINT32, TYPE_INT32, TYPE_UINT64, TYPE_INT64 -> true
        else -> false
    }

    private fun readIntegerValue(input: DataInputStream, valueType: Int): Long? = when (valueType) {
        TYPE_UINT8 -> input.readUnsignedByte().toLong()
        TYPE_INT8 -> input.readByte().toLong()
        TYPE_UINT16 -> {
            val buf = ByteArray(2)
            input.readFully(buf)
            ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).short.toLong() and 0xFFFFL
        }
        TYPE_INT16 -> {
            val buf = ByteArray(2)
            input.readFully(buf)
            ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).short.toLong()
        }
        TYPE_UINT32 -> readUInt32LE(input)
        TYPE_INT32 -> {
            val buf = ByteArray(4)
            input.readFully(buf)
            ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).int.toLong()
        }
        TYPE_UINT64, TYPE_INT64 -> readInt64LE(input)
        else -> null
    }

    private fun skipValue(input: DataInputStream, valueType: Int, fileLen: Long): Boolean {
        return when (valueType) {
            TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> skipExact(input, 1L)
            TYPE_UINT16, TYPE_INT16 -> skipExact(input, 2L)
            TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> skipExact(input, 4L)
            TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> skipExact(input, 8L)
            TYPE_STRING -> {
                val len = readUInt64LE(input)
                if (len < 0L || len > MAX_STRING_BYTES || len > fileLen) return false
                skipExact(input, len)
            }
            TYPE_ARRAY -> {
                val elemType = readUInt32LE(input).toInt()
                val count = readUInt64LE(input)
                if (count < 0L || count > MAX_ARRAY_ELEMENTS_TO_SKIP) return false
                val fixedSize = fixedElementSize(elemType)
                if (fixedSize > 0L) {
                    val total = count * fixedSize
                    if (total < 0L || total > fileLen) return false
                    skipExact(input, total)
                } else {
                    for (j in 0L until count) {
                        if (!skipValue(input, elemType, fileLen)) return false
                    }
                    true
                }
            }
            else -> false
        }
    }

    private fun fixedElementSize(elemType: Int): Long = when (elemType) {
        TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> 1L
        TYPE_UINT16, TYPE_INT16 -> 2L
        TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> 4L
        TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> 8L
        else -> -1L
    }

    private fun skipExact(input: DataInputStream, byteCount: Long): Boolean {
        var remaining = byteCount
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() == -1) return false
                remaining -= 1L
            }
        }
        return true
    }

    private fun readUInt32LE(input: DataInputStream): Long {
        val buf = ByteArray(4)
        input.readFully(buf)
        return ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
    }

    private fun readInt64LE(input: DataInputStream): Long {
        val buf = ByteArray(8)
        input.readFully(buf)
        return ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).long
    }

    private fun readUInt64LE(input: DataInputStream): Long = readInt64LE(input)
}
