package com.example

import com.example.core.portability.PersonaImportResult
import com.example.core.portability.PersonaPortability
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PolicyActionMode
import com.example.data.local.entity.PolicyRuleEntity
import com.example.ui.chat.MarkdownBlock
import com.example.ui.chat.StreamingMarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Stage6RobolectricTest {

    @Test
    fun streamingMarkdown_parsesCodeBlocksTablesLatexAndUnclosedFences() {
        val sample = """
            # Architecture Overview

            Here is **streaming** markdown with `inline` code.

            ```kotlin
            fun greet() = "hi"
            ```

            | Quant | RAM |
            | --- | --- |
            | Q4_K_M | 3.2 GB |
            | Q8_0 | 5.1 GB |

            $$ \frac{a}{b} + \sqrt{x} = \pi $$

            ```python
            def partial():
        """.trimIndent()

        val blocks = StreamingMarkdownParser.parse(sample)
        assertTrue(blocks.any { it is MarkdownBlock.Heading && it.level == 1 })
        assertTrue(blocks.any { it is MarkdownBlock.Paragraph })

        val codeBlocks = blocks.filterIsInstance<MarkdownBlock.CodeBlock>()
        assertEquals(2, codeBlocks.size)
        assertEquals("kotlin", codeBlocks[0].language)
        assertTrue(codeBlocks[0].isClosed)
        assertEquals("python", codeBlocks[1].language)
        assertFalse(codeBlocks[1].isClosed)

        val table = blocks.filterIsInstance<MarkdownBlock.Table>().single()
        assertEquals(listOf("Quant", "RAM"), table.headers)
        assertEquals(2, table.rows.size)

        val math = blocks.filterIsInstance<MarkdownBlock.MathBlock>().single()
        val unicode = StreamingMarkdownParser.renderLatexToUnicode(math.latex)
        assertTrue(unicode.contains("(a)/(b)"))
        assertTrue(unicode.contains("√(x)"))
        assertTrue(unicode.contains("π"))
    }

    @Test
    fun personaPortability_roundTripsCleanlyAndExcludesSecrets() {
        val persona = PersonaEntity(
            id = "p-arch",
            name = "Architect",
            systemPrompt = "Return concise Kotlin.",
            preferredProvider = InferenceProvider.LOCAL,
            modelId = "qwen35-4b-q4km",
            temperature = 0.3f,
            contextLength = 8192,
            governanceMode = GovernanceMode.STRICT,
            isAirGapped = true,
        )
        val rule = PolicyRuleEntity(
            toolName = "http_webhook",
            displayName = "Webhook",
            description = "Outbound POST",
            actionMode = PolicyActionMode.ASK_HUMAN,
            allowedPatternsJson = """["https://example.com/.*"]""",
            maxCallsPerTurn = 2,
            requireSemanticJudge = true,
        )

        val json = PersonaPortability.exportToJson(listOf(persona), listOf(rule))
        assertFalse(json.contains("apiKey"))
        assertFalse(json.contains("bearerToken"))

        val imported = PersonaPortability.importFromJson(json)
        assertTrue(imported is PersonaImportResult.Success)
        val bundle = (imported as PersonaImportResult.Success).bundle
        assertEquals(1, bundle.personas.size)
        assertEquals(8192, bundle.personas.first().contextLength)
        assertEquals(GovernanceMode.STRICT, bundle.personas.first().governanceMode)
        assertTrue(bundle.personas.first().isAirGapped)
        assertEquals(1, bundle.toolRules.size)
        assertEquals(PolicyActionMode.ASK_HUMAN, bundle.toolRules.first().actionMode)
    }

    @Test
    fun personaPortability_enforcesAirGappedLocalAndRejectsInvalidJson() {
        val tampered = """
            {
              "personas": [
                {
                  "name": "Vault",
                  "preferredProvider": "CLOUD",
                  "isAirGapped": true,
                  "contextLength": 999999
                }
              ]
            }
        """.trimIndent()

        val result = PersonaPortability.importFromJson(tampered)
        assertTrue(result is PersonaImportResult.Success)
        val imported = (result as PersonaImportResult.Success).bundle.personas.single()
        assertEquals(InferenceProvider.LOCAL, imported.preferredProvider)
        assertEquals(32768, imported.contextLength)

        assertTrue(PersonaPortability.importFromJson("{bad") is PersonaImportResult.Error)
        assertTrue(PersonaPortability.importFromJson("""{"personas":[]}""") is PersonaImportResult.Error)
        assertTrue(PersonaPortability.importFromJson("   ") is PersonaImportResult.Error)
    }
}
