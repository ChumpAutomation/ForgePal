package com.example.core.security

import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.PolicyDecision
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

object AuditHashChain {
    const val GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000"

    fun computeEntryHash(
        timestamp: Long,
        previousHash: String,
        sessionId: String,
        toolName: String,
        argumentsJson: String,
        policyDecision: PolicyDecision,
        userApproved: Boolean?,
    ): String {
        val canonicalPayload = listOf(
            timestamp.toString(),
            previousHash,
            sessionId,
            toolName,
            argumentsJson,
            policyDecision.name,
            userApproved?.toString() ?: "null",
        ).joinToString(separator = "|")
        return sha256Hex(canonicalPayload.toByteArray(Charsets.UTF_8))
    }

    fun verifyChain(entriesAscending: List<AuditLogEntity>): Boolean {
        var expectedPrevHash = GENESIS_HASH
        for (entry in entriesAscending) {
            if (entry.previousHash != expectedPrevHash) return false
            val recomputed = computeEntryHash(
                timestamp = entry.timestamp,
                previousHash = entry.previousHash,
                sessionId = entry.sessionId,
                toolName = entry.toolName,
                argumentsJson = entry.argumentsJson,
                policyDecision = entry.policyDecision,
                userApproved = entry.userApproved,
            )
            if (entry.entryHash != recomputed) return false
            expectedPrevHash = entry.entryHash
        }
        return true
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.toHexStringCompat()
    }

    fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHexStringCompat()
    }

    private fun ByteArray.toHexStringCompat(): String {
        val chars = CharArray(size * 2)
        val hexDigits = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = hexDigits[v ushr 4]
            chars[i * 2 + 1] = hexDigits[v and 0x0F]
        }
        return String(chars)
    }
}
