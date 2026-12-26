package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.governance.CalculatorTool
import com.example.core.governance.ForgeGateInterceptor
import com.example.core.governance.InterceptionOutcome
import com.example.core.governance.LocalFileReadWriteTool
import com.example.core.governance.ToolExecutionResult
import com.example.core.governance.ToolRegistry
import com.example.core.inference.AgentEvent
import com.example.data.local.ForgePalDatabase
import com.example.data.local.entity.GovernanceMode
import com.example.data.local.entity.InferenceProvider
import com.example.data.local.entity.PersonaEntity
import com.example.data.local.entity.PolicyActionMode
import com.example.data.local.entity.PolicyRuleEntity
import com.example.data.repository.AuditLogRepository
import com.example.data.repository.PolicyRuleRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage4RobolectricTest {

    private lateinit var db: ForgePalDatabase
    private lateinit var auditRepo: AuditLogRepository
    private lateinit var policyRepo: PolicyRuleRepository
    private lateinit var registry: ToolRegistry
    private lateinit var interceptor: ForgeGateInterceptor

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ForgePalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        auditRepo = AuditLogRepository(db.auditLogDao())
        policyRepo = PolicyRuleRepository(db.policyRuleDao())
        registry = ToolRegistry(
            listOf(
                CalculatorTool(),
                LocalFileReadWriteTool(context),
            ),
        )
        interceptor = ForgeGateInterceptor(
            toolRegistry = registry,
            policyRuleRepository = policyRepo,
            auditLogRepository = auditRepo,
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `CalculatorTool evaluates expressions and rejects division by zero`() = runTest {
        val calc = CalculatorTool()
        val ok = calc.execute("""{"expression":"(2 + 3) * 4 - 1"}""")
        assertTrue(ok is ToolExecutionResult.Success)
        assertEquals("19", (ok as ToolExecutionResult.Success).output)

        val err = calc.execute("""{"expression":"10 / 0"}""")
        assertTrue(err is ToolExecutionResult.Error)
    }

    @Test
    fun `LocalFileReadWriteTool confines access strictly inside workspace`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tool = LocalFileReadWriteTool(context)

        val writeOk = tool.execute("""{"action":"write","path":"notes/plan.txt","content":"forge"}""")
        assertTrue(writeOk is ToolExecutionResult.Success)

        val readOk = tool.execute("""{"action":"read","path":"notes/plan.txt"}""")
        assertTrue(readOk is ToolExecutionResult.Success)
        assertEquals("forge", (readOk as ToolExecutionResult.Success).output)

        val escape = tool.execute("""{"action":"read","path":"../../etc/passwd"}""")
        assertTrue(escape is ToolExecutionResult.Error)
    }

    @Test
    fun `evaluateAllowedPatterns fails closed on invalid regex and non-matching target`() {
        val rule = PolicyRuleEntity(
            toolName = "web_search",
            displayName = "Web",
            description = "",
            allowedPatternsJson = """["^https://safe\\.example/.*"]""",
        )
        assertEquals(null, ForgeGateInterceptor.evaluateAllowedPatterns(rule, JSONObject("""{"url":"https://safe.example/a"}""")))
        assertNotNull(ForgeGateInterceptor.evaluateAllowedPatterns(rule, JSONObject("""{"url":"https://evil.example/a"}""")))

        val brokenRegexRule = rule.copy(allowedPatternsJson = """["[unclosed"]""")
        assertNotNull(ForgeGateInterceptor.evaluateAllowedPatterns(brokenRegexRule, JSONObject("""{"url":"https://safe.example/a"}""")))
    }

    @Test
    fun `ForgeGateInterceptor honors OFF passthrough, rate limits, human approval, and hash chain`() = runTest {
        policyRepo.ensureDefaultRulesSeeded()
        val offPersona = PersonaEntity(
            id = "p-off",
            name = "Off",
            systemPrompt = "",
            preferredProvider = InferenceProvider.LOCAL,
            governanceMode = GovernanceMode.OFF,
        )
        val calcProposal = AgentEvent.ToolCallProposal(
            toolName = "calculator",
            argumentsJson = """{"expression":"6*7"}""",
            rawJson = """{"tool":"calculator","arguments":{"expression":"6*7"}}""",
        )

        val offOutcome = interceptor.interceptAndExecute("s1", "t1", offPersona, calcProposal)
        assertTrue(offOutcome is InterceptionOutcome.Allowed)

        // Human sign-off flow on ASK_HUMAN local_file_rw
        policyRepo.upsertRule(
            PolicyRuleEntity(
                toolName = "local_file_rw",
                displayName = "Local File",
                description = "",
                actionMode = PolicyActionMode.ASK_HUMAN,
                allowedPatternsJson = """["^[a-zA-Z0-9._/-]+\\.txt$"]""",
                maxCallsPerTurn = 1,
            ),
        )
        val strictPersona = offPersona.copy(id = "p-strict", governanceMode = GovernanceMode.STRICT)
        val fileProposal = AgentEvent.ToolCallProposal(
            toolName = "local_file_rw",
            argumentsJson = """{"action":"write","path":"ok.txt","content":"signed"}""",
            rawJson = "{}",
        )

        val deferredOutcome = async {
            interceptor.interceptAndExecute("s1", "t2", strictPersona, fileProposal)
        }
        val pending = interceptor.pendingApproval.first { it != null }!!
        interceptor.respondToApproval(pending.id, approved = true)
        val approvedOutcome = deferredOutcome.await()
        assertTrue(approvedOutcome is InterceptionOutcome.Allowed)

        // Second call in same turn hits maxCallsPerTurn=1 (fail-closed)
        val rateLimited = interceptor.interceptAndExecute("s1", "t2", strictPersona, fileProposal)
        assertTrue(rateLimited is InterceptionOutcome.Blocked)

        // Unknown tool fails closed
        val unknown = interceptor.interceptAndExecute(
            "s1",
            "t3",
            strictPersona,
            AgentEvent.ToolCallProposal("mystery_tool", "{}", "{}"),
        )
        assertTrue(unknown is InterceptionOutcome.Blocked)

        // Verify SHA-256 hash chain across all recorded entries
        val report = auditRepo.verifyIntegrity()
        assertTrue(report.isValid)
        assertFalse(report.totalEntries == 0)
    }
}
