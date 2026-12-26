package com.example

import com.example.core.hardware.DeviceHardwareProfiler
import com.example.core.hardware.ModelCompatibility
import com.example.core.security.AuditHashChain
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.PolicyDecision
import com.example.data.repository.ModelCatalogRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForgePalCoreUnitTest {

    @Test
    fun `evaluateCompatibility honors RAM overhead formula across device tiers`() {
        // 0.55 GB model => required = 1.35 * 0.55 + 2.5 = 3.2425 GB
        assertEquals(
            ModelCompatibility.TIGHT_FIT,
            DeviceHardwareProfiler.evaluateCompatibility(
                fileSizeGb = 0.55f,
                totalRamGb = 4.0f,
                availRamGb = 2.4f,
            ),
        )
        assertEquals(
            ModelCompatibility.OPTIMAL,
            DeviceHardwareProfiler.evaluateCompatibility(
                fileSizeGb = 0.55f,
                totalRamGb = 8.0f,
                availRamGb = 5.0f,
            ),
        )
        // 5.6 GB model => required = 1.35 * 5.6 + 2.5 = 10.06 GB
        assertEquals(
            ModelCompatibility.INCOMPATIBLE,
            DeviceHardwareProfiler.evaluateCompatibility(
                fileSizeGb = 5.6f,
                totalRamGb = 8.0f,
                availRamGb = 5.2f,
            ),
        )
        assertEquals(
            ModelCompatibility.OPTIMAL,
            DeviceHardwareProfiler.evaluateCompatibility(
                fileSizeGb = 5.6f,
                totalRamGb = 16.0f,
                availRamGb = 10.5f,
            ),
        )
    }

    @Test
    fun `parseCpuInfoText detects i8mm and asimddp`() {
        val sample = """
            processor	: 0
            Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 asimddp i8mm
        """.trimIndent()
        val flags = DeviceHardwareProfiler.parseCpuInfoText(sample)
        assertTrue(flags.hasI8mm)
        assertTrue(flags.hasDotProd)

        val legacy = "Features\t: fp asimd crc32"
        val legacyFlags = DeviceHardwareProfiler.parseCpuInfoText(legacy)
        assertFalse(legacyFlags.hasI8mm)
        assertFalse(legacyFlags.hasDotProd)
    }

    @Test
    fun `validateAndNormalizeCustomUrl normalizes blob links and rejects invalid hosts`() {
        val normalized = ModelCatalogRepository.validateAndNormalizeCustomUrl(
            "https://huggingface.co/bartowski/Test-GGUF/blob/main/test-q4_k_m.gguf",
        )
        assertNotNull(normalized)
        assertEquals(
            "https://huggingface.co/bartowski/Test-GGUF/resolve/main/test-q4_k_m.gguf",
            normalized?.normalizedUrl,
        )
        assertEquals("test-q4_k_m.gguf", normalized?.fileName)

        assertNull(ModelCatalogRepository.validateAndNormalizeCustomUrl("http://huggingface.co/a/b/c.gguf"))
        assertNull(ModelCatalogRepository.validateAndNormalizeCustomUrl("https://evil.example/a/b/c.gguf"))
        assertNull(ModelCatalogRepository.validateAndNormalizeCustomUrl("https://huggingface.co/a/b/model.bin"))
    }

    @Test
    fun `audit hash chain validates intact sequence and detects tampering`() {
        val t1 = 1000L
        val h1 = AuditHashChain.computeEntryHash(
            timestamp = t1,
            previousHash = AuditHashChain.GENESIS_HASH,
            sessionId = "s1",
            toolName = "model.download.start",
            argumentsJson = """{"modelId":"qwen"}""",
            policyDecision = PolicyDecision.ALLOW,
            userApproved = true,
        )
        val e1 = AuditLogEntity(
            id = 1,
            timestamp = t1,
            previousHash = AuditHashChain.GENESIS_HASH,
            entryHash = h1,
            sessionId = "s1",
            toolName = "model.download.start",
            argumentsJson = """{"modelId":"qwen"}""",
            policyDecision = PolicyDecision.ALLOW,
            userApproved = true,
        )

        val t2 = 2000L
        val h2 = AuditHashChain.computeEntryHash(
            timestamp = t2,
            previousHash = h1,
            sessionId = "s1",
            toolName = "model.verify",
            argumentsJson = """{"valid":true}""",
            policyDecision = PolicyDecision.ALLOW,
            userApproved = true,
        )
        val e2 = AuditLogEntity(
            id = 2,
            timestamp = t2,
            previousHash = h1,
            entryHash = h2,
            sessionId = "s1",
            toolName = "model.verify",
            argumentsJson = """{"valid":true}""",
            policyDecision = PolicyDecision.ALLOW,
            userApproved = true,
        )

        assertTrue(AuditHashChain.verifyChain(listOf(e1, e2)))
        assertFalse(AuditHashChain.verifyChain(listOf(e1.copy(toolName = "tampered"), e2)))
    }
}
