package com.chumpautomation.forgepal.theforge

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.chumpautomation.forgepal.theforge.data.ForgeIsolatedStore
import com.chumpautomation.forgepal.theforge.data.ForgeProvider
import com.chumpautomation.forgepal.theforge.data.ForgeWorkspaceStorage
import com.chumpautomation.forgepal.theforge.network.AirGapBoundaryInterceptor
import com.chumpautomation.forgepal.theforge.network.ForgeCloudClient
import com.chumpautomation.forgepal.theforge.orchestrator.AgentRole
import com.chumpautomation.forgepal.theforge.orchestrator.CloudSource
import com.chumpautomation.forgepal.theforge.orchestrator.ForgeRoleBackendRouter
import com.chumpautomation.forgepal.theforge.orchestrator.LanHostValidator
import com.chumpautomation.forgepal.theforge.orchestrator.RoleBackendConfig
import com.chumpautomation.forgepal.theforge.orchestrator.SpendCapExceededException
import com.chumpautomation.forgepal.theforge.verify.ForgeVerifyRunner
import com.chumpautomation.forgepal.theforge.verify.VerifyTransport
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForgeRoleBackendRouterTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(ForgeIsolatedStore.GATE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        context.getSharedPreferences(ForgeIsolatedStore.SECRETS_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun lanHostValidator_allowsLoopbackRfc1918AndMdnsAndRejectsPublicAndIpv6Mapped() {
        val localResolver: (String) -> List<InetAddress> = { host ->
            when (host) {
                "macbook.local" -> listOf(InetAddress.getByName("192.168.1.55"))
                "evil.local" -> listOf(InetAddress.getByName("8.8.4.4"))
                else -> listOf(InetAddress.getByName(host))
            }
        }
        assertNotNull(LanHostValidator.validateLanBaseUrl("http://127.0.0.1:11434/v1", localResolver))
        assertNotNull(LanHostValidator.validateLanBaseUrl("http://192.168.1.40:8000/v1", localResolver))
        assertNotNull(LanHostValidator.validateLanBaseUrl("http://10.0.0.5:11434/v1", localResolver))
        assertNotNull(LanHostValidator.validateLanBaseUrl("http://172.16.5.2:11434/v1", localResolver))
        assertNotNull(LanHostValidator.validateLanBaseUrl("http://macbook.local:11434/v1", localResolver))

        assertNull(LanHostValidator.validateLanBaseUrl("http://8.8.8.8:11434/v1", localResolver))
        assertNull(LanHostValidator.validateLanBaseUrl("http://[::ffff:8.8.8.8]:11434/v1", localResolver))
        assertNull(LanHostValidator.validateLanBaseUrl("https://api.openai.com/v1", localResolver))
        assertNull(LanHostValidator.validateLanBaseUrl("http://user:pass@192.168.1.2/v1", localResolver))
        assertNull(LanHostValidator.validateLanBaseUrl("http://evil.local:11434/v1", localResolver))
    }

    @Test
    fun router_blocksCloudAndGitHubWhenLocalOnlyOrDisabled() = runTest {
        val store = ForgeIsolatedStore(context)
        val cloudClient = ForgeCloudClient(store)
        val router = ForgeRoleBackendRouter(
            store = store,
            cloudClient = cloudClient,
            localGgufGenerate = { _, _, _, _ -> Result.success("local ok") },
        )

        store.enableForge(acceptedVersion = 1, provider = ForgeProvider.LOCAL_ONLY)

        val aiStudioRes = router.complete(
            role = AgentRole.ARCHITECT,
            config = RoleBackendConfig.ByokCloud(source = CloudSource.FORGE_AI_STUDIO),
            systemPrompt = "sys",
            userPrompt = "usr",
        )
        assertTrue(aiStudioRes.isFailure)
        assertTrue(aiStudioRes.exceptionOrNull()?.message.orEmpty().contains(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE))

        val profileRes = router.complete(
            role = AgentRole.BUILDER,
            config = RoleBackendConfig.ByokCloud(source = CloudSource.API_PROFILE, profileId = "missing"),
            systemPrompt = "sys",
            userPrompt = "usr",
        )
        assertTrue(profileRes.isFailure)
        assertTrue(profileRes.exceptionOrNull()?.message.orEmpty().contains(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE))

        val root = File(context.cacheDir, "gh_local_only_${System.currentTimeMillis()}")
        val storage = ForgeWorkspaceStorage(root)
        storage.createWorkspace("ws_gh", WorkspaceMeta("ws_gh", "GhDemo", createdAtEpochMs = 1L, updatedAtEpochMs = 1L))
        val runner = ForgeVerifyRunner(
            context = context,
            storage = storage,
            store = store,
            onGitHubPushAndDispatch = { _, _ -> Result.success("pushed") },
        )
        val contract = ForgeContract(
            projectName = "GhDemo",
            projectType = ForgeProjectType.ANDROID,
            packageOrModuleRoot = "com.demo",
            buildSystem = ForgeBuildSystem.GRADLE_KTS,
            buildCommand = "./gradlew assembleDebug",
            entryPointFile = "Main.kt",
            files = listOf(ForgeFileSpec("Main.kt", "entry")),
        )
        val ghOutcome = runner.verifyWorkspace("ws_gh", contract, VerifyTransport.GITHUB_ACTIONS)
        assertTrue(!ghOutcome.success)
        assertTrue(ghOutcome.rawLog.contains(AirGapBoundaryInterceptor.AIR_GAP_BLOCKED_MESSAGE))
        root.deleteRecursively()
    }

    @Test
    fun router_lanClientDisablesRedirectsAndEstimatesTokensWhenUsageOmitted() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/redirect/v1/chat/completions") { ex ->
            ex.responseHeaders.add("Location", "https://example.com/exfil")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.createContext("/ok/v1/chat/completions") { ex ->
            val body = """{"choices":[{"message":{"content":"hello world from lan node"}}]}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val store = ForgeIsolatedStore(context)
            store.enableForge(acceptedVersion = 1, provider = ForgeProvider.LOCAL_ONLY)
            val router = ForgeRoleBackendRouter(
                store = store,
                cloudClient = ForgeCloudClient(store),
                localGgufGenerate = { _, _, _, _ -> Result.success("unused") },
            )

            val redirectRes = router.complete(
                role = AgentRole.BUILDER,
                config = RoleBackendConfig.LanOpenAi(
                    baseUrl = "http://127.0.0.1:$port/redirect/v1",
                    modelId = "qwen3:4b",
                ),
                systemPrompt = "system prompt text",
                userPrompt = "user prompt text",
            )
            assertTrue(redirectRes.isFailure)

            val okRes = router.complete(
                role = AgentRole.BUILDER,
                config = RoleBackendConfig.LanOpenAi(
                    baseUrl = "http://127.0.0.1:$port/ok/v1",
                    modelId = "qwen3:4b",
                ),
                systemPrompt = "12345678",
                userPrompt = "12345678",
            )
            assertTrue(okRes.isSuccess)
            val value = okRes.getOrThrow()
            assertEquals("hello world from lan node", value.text)
            assertTrue(value.promptTokens >= 4L)
            assertTrue(value.completionTokens >= 6L)
            assertEquals(0.0, value.estimatedCostUsd, 0.0)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun router_localGgufSerializesConcurrentCallsAndEnforcesSpendCap() = runTest {
        val active = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val store = ForgeIsolatedStore(context)
        store.enableForge(acceptedVersion = 1, provider = ForgeProvider.AI_STUDIO)

        val router = ForgeRoleBackendRouter(
            store = store,
            cloudClient = ForgeCloudClient(store),
            localGgufGenerate = { _, _, _, _ ->
                val cur = active.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, ::maxOf)
                delay(40)
                active.decrementAndGet()
                Result.success("serialized ok")
            },
        )

        val results = (1..3).map {
            async {
                router.complete(
                    role = AgentRole.BUILDER,
                    config = RoleBackendConfig.LocalGguf(),
                    systemPrompt = "sys",
                    userPrompt = "usr $it",
                )
            }
        }.awaitAll()
        assertTrue(results.all { it.isSuccess })
        assertEquals(1, maxConcurrent.get())

        val capRes = router.complete(
            role = AgentRole.PATCHER,
            config = RoleBackendConfig.ByokCloud(
                source = CloudSource.FORGE_AI_STUDIO,
                maxCostUsdPerRun = 0.50,
            ),
            systemPrompt = "sys",
            userPrompt = "usr",
            currentRunCostUsd = 0.51,
        )
        assertTrue(capRes.isFailure)
        assertTrue(capRes.exceptionOrNull() is SpendCapExceededException)
    }
}
