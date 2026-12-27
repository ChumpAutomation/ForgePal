# ForgePal Multi-Agent Execution & Bundled On-Device APK Compiler Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build deterministic multi-agent orchestration with toggleable compile-error auto-fix, a Play-Store-compliant `:compiler` on-device ARM64 APK compiler pipeline, an optional end-user BYO remote cloud sandbox escalation transport, and a searchable in-app Build-to-Deploy FAQ inside ForgePal v19.0.

**Architecture:** Extend `ForgePalDatabase` to Room v5 (`MIGRATION_4_5`) for run/checkpoint/patch persistence, add per-role backend routing (`LocalGguf`, `LanOpenAi`, `ByokCloud`) and a 4-stage `ForgeOrchestrator` (`Architect -> Builder -> Auditor -> Compile/Fix`) inside `com.chumpautomation.forgepal.theforge.*`, and run a 5-stage APK pipeline (`aapt2` -> read-only pre-DEXed `kotlinc`/Compose/`ecj` -> in-APK `D8` -> `ApkZipPackager`/`libzipalign.so` -> in-APK `ApkSigner`) inside an isolated `android:process=":compiler"` service guarded in `ForgePalApp.onCreate()`. Keep all existing ForgePal screens, Air-Gap defaults, `.zip` Gradle export, Termux staging, and GitHub push working seamlessly, and leave BYO remote sandbox configuration empty by default with simple user inputs.

**Tech Stack:** Kotlin 2.4.21, Jetpack Compose (BOM 2026.06.01), Material 3, Room 2.7.0 (KSP 2.3.14), WorkManager 2.10.1, OkHttp 4.10.0, `kotlinx.serialization` 1.8.1, `com.android.tools.build:apksig:8.7.3`, `com.android.tools:r8:8.7.18`, Android Keystore AES-256-GCM, JUnit 4, Robolectric 4.16.1 (SDK 36).

**Spec:** `docs/superpowers/specs/2026-12-26-forgepal-multiagent-ondevice-compiler-design.md`

## Global Constraints

- **Target repo isolation:** All edits stay strictly inside `/home/antigravity/ForgePal` (never touch `/home/antigravity` parent repo).
- **Zero personal sandbox leakage:** Zero occurrences of any personal Cloud Run hostname, GCP project ID, or pre-filled token anywhere in code, defaults, tests, scripts, or assets; BYO sandbox defaults strictly empty (`serverUrl = ""`, `apiToken = ""`).
- **Zero SELinux / W^X violations:** Zero `chmod`, `setExecutable(true)`, or `Runtime.exec("chmod")` calls in `app/src/main/`; execute native binaries strictly from `context.applicationInfo.nativeLibraryDir` with `LD_LIBRARY_PATH`.
- **Android 14–16+ DCL compliance (`targetSdk = 37`):** Every dynamically loaded `.jar`/`.dex` under `filesDir/toolchain/` must call `setReadOnly()` (`0444`) before loading via `DexClassLoader`.
- **Android 11–16+ packaging compliance:** Preserve `ZipEntry.STORED` (`method`, `size`, `compressedSize`, `crc`) for `resources.arsc` and all `STORED` entries from `aapt2 link` before `libzipalign.so -p -f 4`.
- **Process isolation:** `ApkCompilerService` runs in `android:process=":compiler"` (`exported="false"`); `ForgePalApp.onCreate()` installs only `CrashReporter` in `:compiler` and skips Room/LLM/servers.
- **Air-Gap & LAN safety:** `ByokCloud`, `GitHubPushClient`, and non-LAN `ByoSandboxClient` require `gate.isHybridActive && gate.activeProvider != ForgeProvider.LOCAL_ONLY`; `LanOpenAi` restricts hosts to loopback / RFC1918 / link-local / `.local` with `.followRedirects(false)` and DNS validation; `LOCAL_ONLY` unlocks offline `LocalGguf` + `LanOpenAi` + `ON_DEVICE_COMPILER` + `.zip` export + sideload install.
- **Backward compatibility:** Preserve existing `app/build.gradle.kts` `signingConfigs`, `ForgeWorkspaceStorage` layout, Termux/GitHub fallback, and give all new parameters on `ForgeVerifyRunner`, `TheForgeScreen`, and `SettingsHubScreen` default values so existing test suites pass untouched.
- **VM Gradle build note:** In this VM, `repo.maven.apache.org` returns HTTP 429; before running `./gradlew`, ensure `/home/antigravity/.gradle/init.d/jetbrains-mirror.gradle` (outside the ForgePal git repo) prepends `https://cache-redirector.jetbrains.com/maven-central` and `https://cache-redirector.jetbrains.com/plugins.gradle.org/m2` in `gradle.beforeSettings` and `gradle.settingsEvaluated`, and pass `--no-daemon --no-configuration-cache` for deterministic CI runs.

## Review Focus

1. **`:compiler` OOM / process death mid-build:** `ApkCompilerClient` receives `onServiceDisconnected` while a build is active -> must immediately emit a failed `BuildResult` with OOM/escalation guidance rather than suspending forever (pinned in Task 7).
2. **Malformed, path-escaping, or line-shifted LLM unified diffs:** Patcher outputs `../../escape.kt`, missing hunks, shifted lines (±3), or conflicting context -> `UnifiedDiffEngine` must block traversal, apply valid ±3 fuzz hunks atomically, and return `ApplyFailed` without corrupting workspace files (pinned in Task 2).
3. **Compressed `resources.arsc` & writable DCL archives:** Repackaging `base.apk` accidentally deflates `resources.arsc` or leaves a downloaded/imported DEX JAR writable -> `ApkZipPackager` must assert `ZipEntry.STORED` for `resources.arsc` and `ToolchainDownloadWorker` / `CompilerToolchainManager` must assert `!file.canWrite()` (pinned in Tasks 6 & 8).
4. **LAN redirect / DNS-rebinding egress & cleartext public HTTP:** LAN OpenAI endpoint returns `302 -> https://public.example`, uses IPv6-mapped public IPv4 (`::ffff:8.8.8.8`), or user tries cloud/GitHub/public sandbox while in `LOCAL_ONLY` -> validators and routers must block all non-LAN egress and disable redirects (pinned in Tasks 3 & 5).
5. **Interrupted mid-wave orchestrator resume & corrupt `.part` toolchain resume:** Process stops after Stage 2 wrote 2 of 4 files, or `ToolchainDownloadWorker` resumes a corrupt `.part` file whose SHA-256 mismatches -> `ForgeOrchestrator.resumeRun` must skip existing non-empty `DONE` files, regenerate missing files, and preserve accumulated tokens; `ToolchainDownloadWorker` must delete corrupt `.part` files on mismatch (pinned in Tasks 4 & 6).

---

### Task 1: Build Dependencies, Manifest Hardening, Multi-Process Guard & Room v5 Schema

**Files:**
- Modify: `gradle/libs.versions.toml`
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/res/xml/file_provider_paths.xml`
- Create: `app/src/main/res/xml/network_security_config.xml`
- Modify: `app/src/main/java/com/example/ForgePalApp.kt`
- Modify: `app/src/main/java/com/chumpautomation/forgepal/theforge/ForgeContracts.kt`
- Create: `app/src/main/java/com/example/data/local/entity/ForgeOrchestratorEntities.kt`
- Create: `app/src/main/java/com/example/data/local/dao/ForgeOrchestratorDao.kt`
- Modify: `app/src/main/java/com/example/data/local/ForgePalDatabase.kt`
- Test: `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeDatabaseMigrationTest.kt`

**Interfaces:**
- Consumes: `ForgePalDatabase` v4 schema (`MIGRATION_1_2`..`MIGRATION_3_4`), `ForgeContract` / `CompilerErrorDiagnostic` / `VerificationTransport` in `ForgeContracts.kt`, `CrashReporter.install(Context)`.
- Produces:
  - `ForgePalApp.isCompilerProcess(context: Context): Boolean`
  - `typealias CompilerDiagnostic = CompilerErrorDiagnostic` + `CompilerErrorDiagnostic.stableId(): String`
  - `ForgeContract` optional defaulted fields: `minSdk: Int = 26`, `targetSdk: Int = 36`, `applicationId: String? = null`, `composeEnabled: Boolean = true`
  - `VerificationTransport.ON_DEVICE_COMPILER`, `VerificationTransport.BYO_REMOTE_SANDBOX`
  - Entities: `ForgeRunEntity` (`forge_runs`), `ForgeCheckpointEntity` (`forge_stage_checkpoints`, unique index `(runId, stage, stepKey)`, FK cascade), `ForgePatchEntity` (`forge_patches`, FK cascade)
  - `ForgeOrchestratorDao`: `upsertRun`, `getRunById`, `observeRun`, `observeRunsForWorkspace`, `upsertCheckpoint`, `getCheckpointsForRun`, `observeCheckpointsForRun`, `upsertPatch`, `observePatchesForRun`, `updatePatchStatus`, `deleteRun`
  - `ForgePalDatabase.MIGRATION_4_5` and `forgeOrchestratorDao(): ForgeOrchestratorDao`

- [ ] **Step 1: Write failing migration, contract, and process-guard tests**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeDatabaseMigrationTest.kt` with Robolectric (`@Config(sdk = [36])`) tests:
- `migration4To5_preservesExistingTablesAndCreatesForgeTables`: opens a v4 SQLite DB (`SupportSQLiteOpenHelper` / `SQLiteDatabase`), inserts a row in `personas`, executes `ForgePalDatabase.MIGRATION_4_5.migrate(db)`, verifies `forge_runs`, `forge_stage_checkpoints`, `forge_patches` exist, inserts a run + checkpoint + patch, verifies cascade delete removes child rows, and confirms the existing `personas` row is intact.
- `forgeContracts_backwardsCompatibleDefaultsAndStableDiagnosticId`: decodes legacy v1 contract JSON (without `minSdk`/`targetSdk`/`applicationId`/`composeEnabled`), asserts defaults `minSdk == 26`, `targetSdk == 36`, `composeEnabled == true`, and asserts `CompilerDiagnostic.stableId()` is deterministic.
- `processNameGuard_detectsCompilerSuffix`: verifies `ForgePalApp.isCompilerProcessName("com.aistudio.forgepal.xkmrqv:compiler") == true` and main process name returns `false`.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeDatabaseMigrationTest" --no-daemon --no-configuration-cache`
Expected: FAIL with unresolved symbols (`MIGRATION_4_5`, `ForgeRunEntity`, `isCompilerProcessName`).

- [ ] **Step 3: Add Gradle deps (`apksig:8.7.3`, `r8:8.7.18`), manifest & XML security/provider configs**

- In `gradle/libs.versions.toml`: add `apksig = "8.7.3"`, `r8 = "8.7.18"`, and library entries `android-tools-apksig` (`com.android.tools.build:apksig`), `android-tools-r8` (`com.android.tools:r8`).
- In `app/build.gradle.kts`: add `implementation(libs.android.tools.apksig)`, `implementation(libs.android.tools.r8)`, set `packaging { jniLibs { useLegacyPackaging = true } }` and exclude any conflicting `META-INF/LICENSE*`, `META-INF/NOTICE*`, `META-INF/*.kotlin_module` collisions only if needed for `r8`/`apksig` packaging; leave `signingConfigs` untouched.
- Create `app/src/main/res/xml/file_provider_paths.xml` exposing only `theforge_outputs/` (`files-path`) and `theforge_exports/` (`cache-path`).
- Create `app/src/main/res/xml/network_security_config.xml` with `<base-config cleartextTrafficPermitted="true" />` + comment noting app-layer URL validators/interceptors enforce HTTPS-only for all public hosts while permitting RFC1918 LAN HTTP.
- Update `app/src/main/AndroidManifest.xml`: add `REQUEST_INSTALL_PACKAGES`, set `android:extractNativeLibs="true"`, `android:largeHeap="true"`, `android:networkSecurityConfig="@xml/network_security_config"` on `<application>`, register `com.chumpautomation.forgepal.theforge.compiler.ApkCompilerService` (`android:process=":compiler"`, `android:exported="false"`), and register `androidx.core.content.FileProvider` (`android:authorities="${applicationId}.fileprovider"`, `android:exported="false"`, `android:grantUriPermissions="true"`).
- Add minimal placeholder `ApkCompilerService` class stub only if manifest merger/compile requires the class to exist, or verify manifest compiles cleanly (preferred: create `ApkCompilerService` skeleton in Task 1 or wire it once created — check compile; creating a tiny `Service` stub in `ApkCompilerService.kt` avoids manifest verification failures in Task 1).

- [ ] **Step 4: Implement Room v5 entities, DAO, `MIGRATION_4_5`, `ForgeContracts` extensions, and `ForgePalApp` multi-process guard**

- Implement `ForgeRunEntity`, `ForgeCheckpointEntity`, `ForgePatchEntity` in `ForgeOrchestratorEntities.kt` matching spec Section 6.1 columns/indices/FKs verbatim.
- Implement `ForgeOrchestratorDao` in `ForgeOrchestratorDao.kt`.
- Bump `ForgePalDatabase` to `version = 5`, register the 3 entities, add `MIGRATION_4_5`, register it in `addMigrations(...)`.
- Update `ForgeContracts.kt` with defaulted `ForgeContract` fields, `ON_DEVICE_COMPILER` & `BYO_REMOTE_SANDBOX` in `VerificationTransport`, `typealias CompilerDiagnostic = CompilerErrorDiagnostic`, and `fun CompilerErrorDiagnostic.stableId(): String`.
- Update `ForgePalApp.kt`: add `companion object { fun currentProcessName(context: Context): String; fun isCompilerProcessName(name: String?): Boolean }` using `Application.getProcessName()` on API 28+ and `/proc/self/cmdline` fallback on API 26–27; in `onCreate()`, if compiler process, call `CrashReporter.install(this)` and return immediately without initializing `AppContainer` or seeding DB.

- [ ] **Step 5: Run Task 1 + baseline tests and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeDatabaseMigrationTest" --tests "com.chumpautomation.forgepal.theforge.TheForgeUnitAndStoreTest" --no-daemon --no-configuration-cache`
Expected: PASS (0 failures).

```bash
git add gradle/libs.versions.toml app/build.gradle.kts app/src/main/AndroidManifest.xml app/src/main/res/xml/ app/src/main/java/com/example/ForgePalApp.kt app/src/main/java/com/example/data/local/ app/src/main/java/com/chumpautomation/forgepal/theforge/ForgeContracts.kt app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ApkCompilerService.kt app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeDatabaseMigrationTest.kt
git commit -m "feat(forge): add Room v5 orchestrator schema, manifest hardening, and :compiler process guard"
```

---

### Task 2: Compiler Diagnostic Parser, Unified Diff Engine & Deterministic Static Auditor

**Files:**
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/CompilerDiagnosticParser.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/UnifiedDiffEngine.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/StaticProjectAuditor.kt`
- Test: `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeParsingAndAuditTest.kt`

**Interfaces:**
- Consumes: `CompilerDiagnostic`, `ForgeContract`, `ForgeWorkspacePaths.resolveTreeFile`, `ForgeWorkspaceStorage`.
- Produces:
  - `CompilerDiagnosticParser.parse(rawLog: String, workspaceTreeRoot: File? = null): List<CompilerDiagnostic>`
  - `data class UnifiedFileDiff(val targetPath: String, val hunks: List<DiffHunk>, val rawDiff: String)`
  - `sealed interface DiffApplyResult { data class Applied(val updatedContent: String, val appliedHunks: Int); data class ApplyFailed(val reason: String); data class UnsafePath(val path: String) }`
  - `UnifiedDiffEngine.parseDiffs(rawText: String): List<UnifiedFileDiff>`
  - `UnifiedDiffEngine.applyDiff(originalContent: String, diff: UnifiedFileDiff, maxFuzzLines: Int = 3): DiffApplyResult`
  - `UnifiedDiffEngine.applyToWorkspace(storage: ForgeWorkspaceStorage, workspaceId: String, diff: UnifiedFileDiff): DiffApplyResult`
  - `data class StaticAuditReport(val diagnostics: List<CompilerDiagnostic>, val requiresFullGradleEscalation: Boolean, val escalationReasons: List<String>)`
  - `StaticProjectAuditor.audit(storage: ForgeWorkspaceStorage, workspaceId: String, contract: ForgeContract): StaticAuditReport`

- [ ] **Step 1: Write failing tests for all 5 compiler log formats, diff engine edge cases (Review Focus #2), and static auditor**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeParsingAndAuditTest.kt`:
- `diagnosticParser_parsesAapt2KotlincEcjD8AndGradleFormats`: feeds sample stderr lines from `aapt2`, `kotlinc` (`e: file:///.../MainActivity.kt:14:9 ...` and `Foo.kt:5:3: error: ...`), `ecj` (`1. ERROR in /tmp/R.java (at line 12)`), `d8`, and Gradle `FAILURE:`, asserting exact normalized `filePath`, `line`, `column`, `severity`, `message`, and deduplication.
- `unifiedDiffEngine_appliesExactAndFuzzHunksAndRejectsTraversalAndConflict`:
  - Applies a clean multi-line unified diff and verifies output.
  - Applies a diff whose `@@` header is shifted by +2 lines (within ±3 fuzz) and succeeds.
  - Rejects `--- a/../../evil.kt` / `+++ b/../../evil.kt` with `DiffApplyResult.UnsafePath` and leaves workspace untouched.
  - Rejects non-matching context with `DiffApplyResult.ApplyFailed` and preserves original file bytes verbatim.
- `staticAuditor_rejectsXxeDetectsPermissionsAndFlagsFullGradleEscalation`:
  - Creates a workspace with malformed XML containing a `<!DOCTYPE foo [<!ENTITY xxe ...>]>` declaration -> reports XML/XXE error without resolving external entity.
  - Creates Kotlin code referencing `HttpURLConnection` / `CameraManager` without manifest `INTERNET`/`CAMERA` permissions and missing `LAUNCHER` intent-filter -> reports missing permissions & launcher diagnostic.
  - Creates `app/build.gradle.kts` containing `ksp(` and `androidx.room` -> asserts `requiresFullGradleEscalation == true` and `ESCALATION_RECOMMENDED` warning emitted.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeParsingAndAuditTest" --no-daemon --no-configuration-cache`
Expected: FAIL with unresolved classes.

- [ ] **Step 3: Implement `CompilerDiagnosticParser.kt`, `UnifiedDiffEngine.kt`, and `StaticProjectAuditor.kt`**

- `CompilerDiagnosticParser.kt`: regex matchers for `kotlinc`, `aapt2`, `ecj` (multi-line error block), `d8`, and Gradle failures; strips absolute workspace prefixes to relative paths (`app/src/...`).
- `UnifiedDiffEngine.kt`: parses fenced or raw unified diffs, normalizes `a/` and `b/` prefixes, validates target path via `ForgeWorkspacePaths.isSafeRelativePath` and `resolveTreeFile`, matches context lines at declared offset then searches ±1..`maxFuzzLines`, writes atomically via `ForgeWorkspaceStorage.writeProjectFile`.
- `StaticProjectAuditor.kt`: configures `DocumentBuilderFactory` with `http://apache.org/xml/features/disallow-doctype-decl = true` and `external-general-entities = false`; verifies package vs directory path, manifest `<intent-filter>` with `MAIN`+`LAUNCHER`, inferred permissions (`INTERNET`, `CAMERA`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`), and scans `build.gradle.kts` / Kotlin imports for `ksp(`, `kapt(`, `hilt`, `androidx.room`, `externalNativeBuild`, `cmake`, `ndk`.

- [ ] **Step 4: Run test to verify it passes and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeParsingAndAuditTest" --no-daemon --no-configuration-cache`
Expected: PASS.

```bash
git add app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/ app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeParsingAndAuditTest.kt
git commit -m "feat(forge): add compiler diagnostic parser, unified diff engine, and static auditor"
```

---

### Task 3: Per-Role Backend Router & Air-Gap / LAN Host Enforcement

**Files:**
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/ForgeRoleBackendModels.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/LanHostValidator.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/ForgeRoleBackendRouter.kt`
- Modify: `app/src/main/java/com/chumpautomation/forgepal/theforge/TheForgeModule.kt`
- Modify: `app/src/main/java/com/chumpautomation/forgepal/theforge/verify/ForgeVerifyRunner.kt`
- Test: `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeRoleBackendRouterTest.kt`

**Interfaces:**
- Consumes: `ForgeIsolatedStore`, `ForgeCloudClient`, `ApiCredentialStore` (`ApiProfile`, `isLocalOrLanUrl`), `LocalLlamaEngine` adapter lambda.
- Produces:
  - `enum class AgentRole { ARCHITECT, BUILDER, AUDITOR, PATCHER }`
  - `enum class CloudSource { FORGE_AI_STUDIO, FORGE_OPENROUTER, API_PROFILE }`
  - `@Serializable sealed interface RoleBackendConfig` (`LocalGguf`, `LanOpenAi`, `ByokCloud`)
  - `data class RoleCompletionResult(val text: String, val promptTokens: Long, val completionTokens: Long, val estimatedCostUsd: Double, val backendLabel: String)`
  - `class SpendCapExceededException(val currentUsd: Double, val capUsd: Double) : IllegalStateException`
  - `LanHostValidator.validateLanBaseUrl(rawUrl: String, dnsResolver: (String) -> List<InetAddress> = ...): String?`
  - `ForgeRoleBackendRouter.complete(role: AgentRole, config: RoleBackendConfig, systemPrompt: String, userPrompt: String, forceJsonOutput: Boolean = false, currentRunCostUsd: Double = 0.0): Result<RoleCompletionResult>`

- [ ] **Step 1: Write failing tests covering Air-Gap, `LOCAL_ONLY`, LAN redirect/IPv6-mapped rejection (Review Focus #4), `LocalGguf` mutex, and spend cap**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeRoleBackendRouterTest.kt`:
- `lanHostValidator_allowsLoopbackRfc1918AndMdnsAndRejectsPublicAndIpv6Mapped`:
  - Accepts `http://127.0.0.1:11434/v1`, `http://192.168.1.40:8000/v1`, `http://10.0.0.5:11434/v1`, `http://172.16.5.2:11434/v1`, `http://macbook.local:11434/v1` (with stubbed RFC1918 DNS).
  - Rejects `http://8.8.8.8:11434/v1`, `http://[::ffff:8.8.8.8]:11434/v1`, `https://api.openai.com/v1`, `http://user:pass@192.168.1.2/v1`, and a `.local` hostname whose stubbed DNS returns a public IP.
- `router_blocksCloudAndGitHubWhenLocalOnlyOrDisabled`: enables `ForgeIsolatedStore` with `ForgeProvider.LOCAL_ONLY`, verifies `ByokCloud` (`FORGE_AI_STUDIO` and `API_PROFILE`) fails with `AIR_GAP_BLOCKED` and `ForgeVerifyRunner.verifyWorkspace(..., GITHUB_ACTIONS)` fails with `AIR_GAP_BLOCKED`.
- `router_lanClientDisablesRedirectsAndEstimatesTokensWhenUsageOmitted`: spins up a local `ServerSocket` / `HttpServer` returning `302 Location: https://example.com` (must fail, not follow redirect) and a `200` OpenAI JSON response without `usage` (asserts `promptTokens` & `completionTokens` estimated via `chars / 4`).
- `router_localGgufSerializesConcurrentCallsAndEnforcesSpendCap`: launches 3 concurrent `LocalGguf` calls asserting max in-flight concurrency == `1`, and calls `ByokCloud` with `currentRunCostUsd = 0.51`, `maxCostUsdPerRun = 0.50` asserting `SpendCapExceededException`.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeRoleBackendRouterTest" --no-daemon --no-configuration-cache`
Expected: FAIL with unresolved classes.

- [ ] **Step 3: Implement `ForgeRoleBackendModels.kt`, `LanHostValidator.kt`, `ForgeRoleBackendRouter.kt`, and `LOCAL_ONLY` GitHub guard**

- Implement `LanHostValidator` checking scheme (`http`/`https`), no `userInfo`, explicit IPv4-mapped IPv6 extraction (`::ffff:a.b.c.d`), `InetAddress` private/loopback/link-local verification across all resolved DNS addresses.
- Implement `ForgeRoleBackendRouter` with:
  - `Mutex` guarding `LocalGguf` execution (`concurrency = 1`).
  - Dedicated LAN `OkHttpClient` with `.followRedirects(false).followSslRedirects(false)` and custom `Dns` interceptor validating every resolved `InetAddress` via `LanHostValidator`.
  - Cloud execution checking `gate.isHybridActive && gate.activeProvider != ForgeProvider.LOCAL_ONLY`, honoring `maxCostUsdPerRun`, computing USD cost from `ApiProfile.inputPricePer1MUsd` / `outputPricePer1MUsd`, and falling back to `chars / 4` token estimation when `usage` is absent.
- In `TheForgeModule.pushWorkspaceTree` and `ForgeVerifyRunner.verifyGitHubActions`, add `gate.activeProvider == ForgeProvider.LOCAL_ONLY` to the `AIR_GAP_BLOCKED` check.

- [ ] **Step 4: Run tests to verify pass and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeRoleBackendRouterTest" --tests "com.chumpautomation.forgepal.theforge.TheForgeUnitAndStoreTest" --no-daemon --no-configuration-cache`
Expected: PASS.

```bash
git add app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/ app/src/main/java/com/chumpautomation/forgepal/theforge/TheForgeModule.kt app/src/main/java/com/chumpautomation/forgepal/theforge/verify/ForgeVerifyRunner.kt app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeRoleBackendRouterTest.kt
git commit -m "feat(forge): add per-role backend router with LAN validator and spend guard"
```

---

### Task 4: Multi-Agent Orchestrator Engine (`ForgeOrchestrator.kt`)

**Files:**
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/ForgeOrchestratorModels.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/ForgeOrchestrator.kt`
- Test: `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeOrchestratorTest.kt`

**Interfaces:**
- Consumes: `ForgeOrchestratorDao`, `ForgeWorkspaceStorage`, `ForgeRoleBackendRouter`, `StaticProjectAuditor`, `CompilerDiagnosticParser`, `UnifiedDiffEngine`, `VerifyTransport`.
- Produces:
  - `fun interface CompileTransportDispatcher { suspend fun compile(request: OrchestratorCompileRequest, onProgress: (Int, String) -> Unit, onLogLine: (String, Boolean) -> Unit): OrchestratorCompileResult }`
  - `enum class OrchestratorStage { ARCHITECT, BUILDER, AUDITOR, COMPILE, FIX, COMPLETED, FAILED, PAUSED, CANCELLED }`
  - `enum class SigningMode { DEBUG_AUTO, RELEASE_USER_KEYSTORE }`
  - `data class ForgeRunConfig(val workspaceId: String, val projectName: String, val userPrompt: String, val roleBackends: Map<AgentRole, RoleBackendConfig>, val verifyTransport: VerifyTransport, val signingMode: SigningMode = SigningMode.DEBUG_AUTO, val enableAutoFixLoop: Boolean = true, val maxAutoFixRetries: Int = 3)`
  - `data class ForgeExecutionUiState(...)` exposed as `val state: StateFlow<ForgeExecutionUiState>`
  - `ForgeOrchestrator`: `startRun(config: ForgeRunConfig): String`, `resumeRun(runId: String)`, `pauseRun()`, `cancelRun()`, `updateLoopConfig(runId: String, enableAutoFixLoop: Boolean, maxAutoFixRetries: Int)`, `sendSelectedDiagnosticsToPatcher(runId: String, diagnosticIds: Set<String>)`, `acceptPatch(patchId: String): DiffApplyResult`, `rejectPatch(patchId: String)`, `runCompileOnly(runId: String)`

- [ ] **Step 1: Write failing tests covering all 4 stages, loop controls, manual patcher, diff acceptance, 64 KB cap, and crash-resume (Review Focus #5)**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeOrchestratorTest.kt` using an in-memory Room `ForgePalDatabase`:
- `orchestrator_executes4StagesAndEnforcesAndroidScaffold`: stubs Architect JSON missing `settings.gradle.kts` -> verifies mandatory Android scaffold files are added, Builder writes files in topological wave order, Audit runs, Compile succeeds, and Room records `SUCCEEDED` + `outputApkPath`.
- `orchestrator_autoFixLoopRetriesUpToCapAndSucceedsOnSecondCompile`: Compile fails on attempt 1 with `kotlinc` error -> Patcher returns valid unified diff -> Compile succeeds on attempt 2 -> asserts `retryCount == 1`, `status == SUCCEEDED`, and updated file on disk.
- `orchestrator_respectsEnableAutoFixFalseAndManualSelectedDiagnostics`: runs with `enableAutoFixLoop = false`, Compile fails with 2 errors -> asserts orchestrator halts in `PAUSED_FOR_REVIEW` with `retryCount == 0`; calls `sendSelectedDiagnosticsToPatcher(runId, setOf(diag1.stableId()))` -> verifies Patcher prompt includes only `diag1`, creates `PENDING_REVIEW` `ForgePatchEntity` (file NOT yet modified until `acceptPatch(patchId)` is called).
- `orchestrator_capsRetriesAtMaxAutoFixRetriesAndHandlesPatchApplyFailure`: runs with `maxAutoFixRetries = 2` and always-failing compile -> asserts exactly 2 patch attempts; also tests invalid diff context marks patch `APPLY_FAILED` and pauses cleanly.
- `orchestrator_resumesMidWavePreservingTokensAndSkipsDoneFiles`: seeds a Room run + 2 `DONE` file checkpoints (1 file present on disk, 1 deleted/empty) + 2 pending files + existing `totalPromptTokens = 500` -> `resumeRun(runId)` skips the existing `DONE` file, regenerates the deleted + pending files, and accumulates tokens starting from 500 (never resetting to 0).
- `orchestrator_capsCheckpointPayloadAt64KbWhileSavingFullLogOnDisk`: emits a 150 KB compile log -> asserts Room checkpoint `payloadJson.toByteArray().size <= 65_536` while `storage.loadBuildErrors(workspaceId)` holds the complete log.
- `orchestrator_detectsDependencyCycleInBuilderStage`: contract with `A -> B -> A` fails cleanly with cycle path message.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeOrchestratorTest" --no-daemon --no-configuration-cache`
Expected: FAIL with unresolved `ForgeOrchestrator`.

- [ ] **Step 3: Implement `ForgeOrchestratorModels.kt` and `ForgeOrchestrator.kt`**

- Implement topological sort with cycle detection, `ARCHITECT_CRITICAL`-first wave grouping, `Semaphore(3)` concurrency for LAN/Cloud vs `1` for `LocalGguf`, deterministic Android scaffold enforcement (`AndroidManifest.xml`, `app/src/main/res/values/strings.xml`, `themes.xml`, `settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`), Stage 3 deterministic + LLM audit (auto-applying clean Auditor diffs only when `enableAutoFixLoop == true`), Stage 4 compile + structured diagnostic parsing + unified-diff Patcher loop capped at `maxAutoFixRetries.coerceIn(0, 5)`, 64 KB Room payload truncation, and full `resumeRun` / `pauseRun` / `cancelRun` / `acceptPatch` / `rejectPatch`.

- [ ] **Step 4: Run tests to verify pass and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeOrchestratorTest" --no-daemon --no-configuration-cache`
Expected: PASS.

```bash
git add app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/ForgeOrchestratorModels.kt app/src/main/java/com/chumpautomation/forgepal/theforge/orchestrator/ForgeOrchestrator.kt app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeOrchestratorTest.kt
git commit -m "feat(forge): implement checkpointed 4-stage multi-agent ForgeOrchestrator"
```

---

### Task 5: Optional End-User BYO Remote Cloud Sandbox (`ByoSandboxStore`, `ByoSandboxClient`, `ByoSandboxSetupDialog`)

**Files:**
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/sandbox/ByoSandboxStore.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/sandbox/ByoSandboxClient.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/sandbox/ByoSandboxSetupDialog.kt`
- Test: `app/src/test/java/com/chumpautomation/forgepal/theforge/ByoSandboxTest.kt`

**Interfaces:**
- Consumes: `AndroidKeystoreCipher` / `SecretCipher`, `ForgeIsolatedStore`, `ForgeWorkspaceStorage`, `LanHostValidator`.
- Produces:
  - `data class ByoSandboxConfig(val serverUrl: String = "", val apiToken: String = "", val displayName: String = "", val allowHttpOnLan: Boolean = false) { val isConfigured: Boolean }`
  - `ByoSandboxStore`: `config: StateFlow<ByoSandboxConfig>`, `save(serverUrl, apiToken, displayName, allowHttpOnLan): Result<ByoSandboxConfig>`, `parsePairingJson(rawJson: String): Result<Pair<String, String>>`, `clear()`
  - `ByoSandboxClient`: `checkHealth(serverUrl, apiToken, allowHttpOnLan): Result<SandboxHealthInfo>`, `runRemoteBuild(workspaceId, signingMode, outputDir, onProgress, onLogLine): OrchestratorCompileResult`
  - `@Composable fun ByoSandboxSetupDialog(initialConfig: ByoSandboxConfig, onDismiss: () -> Unit, onSave: (ByoSandboxConfig) -> Result<ByoSandboxConfig>, onClear: () -> Unit, onTestConnection: suspend (String, String, Boolean) -> Result<SandboxHealthInfo>, onOpenHostGuideFaq: () -> Unit)`

- [ ] **Step 1: Write failing tests for empty defaults, zero leakage, HTTPS/LAN guard (Review Focus #4), Pairing JSON, SSE reconnect dedup, and streamed download**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/ByoSandboxTest.kt`:
- `byoSandboxStore_defaultsEmptyEncryptsAndEnforcesHttpsOnPublicHosts`: asserts default `serverUrl == ""`, `apiToken == ""`, `isConfigured == false`; rejects `http://sandbox.example.com`; accepts `https://your-sandbox.example.com`; accepts `http://192.168.1.50:8080` only when `allowHttpOnLan == true`; tests Pairing JSON `{"serverUrl":"https://your-sandbox.example.com","apiToken":"tok-123"}` and `clear()`.
- `byoSandboxClient_blocksRemoteWhenAirGappedOrLocalOnly`: asserts `runRemoteBuild` returns `AIR_GAP_BLOCKED` for public HTTPS server when `ForgeIsolatedStore` is disabled or `LOCAL_ONLY`.
- `byoSandboxClient_syncsTextAndBinaryStreamsSseWithReconnectDedupAndDownloadsArtifact`: runs a lightweight local JVM `HttpServer` serving `/health`, `/api/v1/projects/{id}/sync` (verifies UTF-8 + Base64 binary file payloads and SHA-256 skip), `/api/v1/projects/{id}/builds`, `/api/v1/builds/{id}/events` (drops connection after event 1, replays event 1 + sends event 2 + completion on reconnect -> asserts event 1 is not duplicated), and `/api/v1/builds/{id}/artifact` (chunked transfer with `Range` resume check -> writes APK bytes to `outputDir`).

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ByoSandboxTest" --no-daemon --no-configuration-cache`
Expected: FAIL with unresolved classes.

- [ ] **Step 3: Implement `ByoSandboxStore.kt`, `ByoSandboxClient.kt`, and `ByoSandboxSetupDialog.kt`**

- `ByoSandboxStore.kt`: uses `AndroidKeystoreCipher(keyAlias = "forgepal_byo_sandbox_aes256_gcm")` with Robolectric fallback, never pre-populates any URL/token.
- `ByoSandboxClient.kt`: implements `/health`, delta `/sync` (text + Base64 binary with SHA-256), `/builds`, SSE `/events` with `lastEventId`/sequence deduplication on reconnect, and streaming `/artifact` with `Range` resume; zero hardcoded URLs or tokens.
- `ByoSandboxSetupDialog.kt`: Material 3 dialog with Server URL, masked API Token, Paste Pairing JSON button, Allow HTTP on LAN toggle, Test Connection status chip, Clear/Disconnect button, and **"How to host your own sandbox"** button invoking `onOpenHostGuideFaq`.

- [ ] **Step 4: Run tests to verify pass and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ByoSandboxTest" --no-daemon --no-configuration-cache`
Expected: PASS.

```bash
git add app/src/main/java/com/chumpautomation/forgepal/theforge/sandbox/ app/src/test/java/com/chumpautomation/forgepal/theforge/ByoSandboxTest.kt
git commit -m "feat(forge): add optional BYO remote cloud sandbox store, client, and setup dialog"
```

---

### Task 6: On-Device Toolchain Manager, Manifest, Resumable `WorkManager` Downloader & Offline `.zip` Import

**Files:**
- Create: `app/src/main/assets/toolchain_manifest.json`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/CompilerToolchainManager.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ToolchainDownloadWorker.kt`
- Create: `app/src/main/jniLibs/arm64-v8a/README.md`
- Create: `scripts/fetch-arm64-native-tools.sh`
- Create: `scripts/build-ondevice-toolchain-bundle.sh`
- Test: `app/src/test/java/com/chumpautomation/forgepal/theforge/ToolchainManagerAndWorkerTest.kt`

**Interfaces:**
- Consumes: `WorkManager`, `OkHttpClient`, `com.android.tools.r8.D8` (in-APK `r8` dep), `ForgeIsolatedStore`.
- Produces:
  - `@Serializable data class ToolchainArtifactSpec(val id: String, val relativePath: String, val url: String, val mirrorUrl: String? = null, val sha256: String, val sizeBytes: Long, val requiresDexBootstrap: Boolean = false, val extractEntryPath: String? = null, val license: String)`
  - `@Serializable data class ToolchainManifest(val version: String, val minFreeDiskBytes: Long, val recommendedRamMb: Long, val artifacts: List<ToolchainArtifactSpec>)`
  - `data class ToolchainStatus(val nativeAbiSupported: Boolean, val nativeBinariesPresent: Boolean, val allArtifactsReady: Boolean, val allDexReadOnly: Boolean, val freeDiskBytes: Long, val totalRamMb: Long, val missingArtifacts: List<String>)`
  - `CompilerToolchainManager`: `loadManifest()`, `isNativeCompilerAvailable(): Boolean`, `inspectStatus(): ToolchainStatus`, `toolchainRootDir(): File`, `verifySha256(file: File, expectedHex: String): Boolean`, `importOfflineBundleZip(zipInput: InputStream, manifest: ToolchainManifest): Result<ToolchainStatus>`, `bootstrapDexArtifact(inputJar: File, outputDexJar: File, minSdk: Int = 26): Result<File>` (marks `outputDexJar.setReadOnly()`), `enqueueDownload(context: Context)`
  - `ToolchainDownloadWorker : CoroutineWorker` with testable `downloadAndVerifyArtifact(...)` companion/helper.

- [ ] **Step 1: Write failing tests for native check, SHA-256 mismatch cleanup (Review Focus #5), `Range` 206 resume, read-only DCL flags (Review Focus #3), and offline `.zip` import**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/ToolchainManagerAndWorkerTest.kt`:
- `toolchainManager_detectsNativeBinaryAvailabilityAndPreflight`: verifies `isNativeCompilerAvailable()` returns `false` when `libaapt2.so` or `libzipalign.so` is absent in fake `nativeLibraryDir` and `true` when both exist on `arm64-v8a`.
- `downloadWorker_resumesWithRange206FallsBackOn429AndSetsReadOnly`: serves an artifact over local `HttpServer` supporting HTTP `Range` (`206 Partial Content`) with pre-seeded half `.part` file -> verifies final file SHA-256 matches, `.part` removed, and `!finalFile.canWrite()`. Also verifies HTTP `429` on primary URL transparently falls back to `mirrorUrl`.
- `downloadWorker_deletesCorruptPartOnSha256Mismatch`: pre-seeds corrupt `.part` file whose assembled bytes fail SHA-256 -> verifies download returns failure, final file is NOT created, and corrupt `.part` file is deleted.
- `offlineBundleImport_verifiesManifestRejectsZipSlipAndMarksReadOnly`: creates a valid offline `.zip` matching a test manifest -> verifies extraction + `!file.canWrite()`; creates a zip containing `../evil.jar` -> verifies rejection.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ToolchainManagerAndWorkerTest" --no-daemon --no-configuration-cache`
Expected: FAIL with unresolved classes.

- [ ] **Step 3: Implement `toolchain_manifest.json`, `CompilerToolchainManager.kt`, `ToolchainDownloadWorker.kt`, and packaging scripts**

- Create `app/src/main/assets/toolchain_manifest.json` pinning official upstream Google (`dl.google.com`) and Maven Central (`repo.maven.apache.org` with `cache-redirector.jetbrains.com/maven-central` `mirrorUrl`) entries for `android.jar` (platform zip extract), `kotlin-stdlib`, Compose runtime/UI/Foundation/Material3 compile stubs, `kotlin-compiler-embeddable`, `kotlin-compose-compiler-plugin-embeddable`, and `ecj-3.38.0` (`minFreeDiskBytes = 524_288_000`, `recommendedRamMb = 4096`).
- Implement `CompilerToolchainManager.kt` and `ToolchainDownloadWorker.kt` with zero `chmod`/`setExecutable`, strict `setReadOnly()` (`0444`) on every finalized `.jar`/`.dex`, atomic `.tmp` -> rename, and in-APK `D8.run(...)` bootstrap helper.
- Add `app/src/main/jniLibs/arm64-v8a/README.md`, `scripts/fetch-arm64-native-tools.sh` (Termux ARM64 `aapt2` + `zipalign` + Bionic `.so` `patchelf` script), and `scripts/build-ondevice-toolchain-bundle.sh` (offline pre-DEXed `.zip` builder + SHA-256 manifest printer).

- [ ] **Step 4: Run tests to verify pass and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ToolchainManagerAndWorkerTest" --no-daemon --no-configuration-cache`
Expected: PASS.

```bash
git add app/src/main/assets/toolchain_manifest.json app/src/main/jniLibs/arm64-v8a/README.md scripts/ app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/CompilerToolchainManager.kt app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ToolchainDownloadWorker.kt app/src/test/java/com/chumpautomation/forgepal/theforge/ToolchainManagerAndWorkerTest.kt
git commit -m "feat(compiler): add toolchain manager, SHA-256 resumable worker, offline import, and packaging scripts"
```

---

### Task 7: Isolated `:compiler` Service (`ApkCompilerService`), Messenger IPC Client (`ApkCompilerClient`), Keystore & Zip Packager

**Files:**
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/DebugKeystoreGenerator.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ReleaseKeystoreStore.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ApkZipPackager.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ApkCompilerProtocol.kt`
- Modify: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ApkCompilerService.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ApkCompilerClient.kt`
- Test: `app/src/test/java/com/chumpautomation/forgepal/theforge/ApkCompilerSupportAndIpcTest.kt`

**Interfaces:**
- Consumes: `AndroidKeystoreCipher`, `SigningMode`, `CompilerDiagnostic`, `com.android.apksig.ApkSigner`, `com.android.apksig.ApkVerifier`.
- Produces:
  - `DebugKeystoreGenerator.ensureDebugKeystore(keysDir: File): KeystoreMaterial` (pure-Kotlin RSA-2048 DER X.509v3 self-signed cert valid 10,000 days stored in `debug.p12`, password `"android"`, alias `"androiddebugkey"`)
  - `ReleaseKeystoreStore`: `importKeystore(input: InputStream, storePassword: String, keyAlias: String, keyPassword: String): Result<Unit>`, `loadKeystoreMaterial(): KeystoreMaterial?`, `isConfigured(): Boolean`, `clear()`
  - `ApkZipPackager.packageApk(baseApk: File, dexFiles: List<File>, assetsDir: File?, outputUnalignedApk: File)`
  - `ApkCompilerProtocol`: message constants `MSG_START_BUILD`, `MSG_CANCEL_BUILD`, `MSG_CLEANUP`, `MSG_STAGE_PROGRESS`, `MSG_LOG_LINE`, `MSG_BUILD_RESULT` + `Bundle` codecs
  - `ApkCompilerClient`: `compile(request: CompilerBuildRequest, onProgress: (Int, Int, String, String) -> Unit, onLogLine: (String, Boolean) -> Unit): CompilerBuildResult`, `cancelBuild(buildId: String)`, `scheduleIdleUnbind(delayMs: Long = 30_000L)`

- [ ] **Step 1: Write failing tests for pure-Kotlin `debug.p12` + `ApkSigner`/`ApkVerifier`, `ReleaseKeystoreStore`, `STORED` `resources.arsc` (Review Focus #3), and `:compiler` OOM disconnect recovery (Review Focus #1)**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/ApkCompilerSupportAndIpcTest.kt`:
- `debugKeystoreGenerator_createsValidRsa2048Pkcs12AcceptedByApkSignerAndVerifier`: generates `debug.p12`, verifies it loads with `KeyStore.getInstance("PKCS12")`, signs a minimal valid zip APK using `ApkSigner.Builder` (v1/v2/v3 enabled), and asserts `ApkVerifier.Builder(signedApk).build().verify().isVerified == true`.
- `releaseKeystoreStore_encryptsCredentialsAndClearsCleanly`: imports generated `.p12` bytes + passwords, asserts `isConfigured() == true`, loads material back, and clears cleanly.
- `apkZipPackager_preservesStoredResourcesArscAndMergesMultiDexAndAssets`: constructs a `base.apk` with `ZipEntry.STORED` `resources.arsc` + `DEFLATED` `AndroidManifest.xml`, merges `classes.dex`, `classes2.dex`, and `assets/hello.txt` -> opens output `ZipFile` and asserts `getEntry("resources.arsc").method == ZipEntry.STORED` with matching CRC/size, plus both dex files and asset present.
- `apkCompilerClient_handlesServiceDisconnectOomMidBuildWithoutHanging`: starts a `compile(...)` call against a test binder hook, invokes `onServiceDisconnected(...)` mid-build -> asserts `compile(...)` completes immediately (within 2s timeout) with `success == false`, `exitCode == -1`, and `errorSummary` advising memory cleanup or BYO Cloud Sandbox escalation.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ApkCompilerSupportAndIpcTest" --no-daemon --no-configuration-cache`
Expected: FAIL with unresolved classes.

- [ ] **Step 3: Implement `DebugKeystoreGenerator.kt`, `ReleaseKeystoreStore.kt`, `ApkZipPackager.kt`, `ApkCompilerProtocol.kt`, `ApkCompilerService.kt`, and `ApkCompilerClient.kt`**

- Implement minimal pure-Kotlin ASN.1 DER encoder inside `DebugKeystoreGenerator.kt` (no `sun.security.x509`, no extra BouncyCastle dependency) producing an X.509v3 self-signed certificate signed with `SHA256withRSA`.
- Implement `ApkZipPackager.kt` preserving `STORED` metadata (`method`, `size`, `compressedSize`, `crc`) for `resources.arsc` and any `STORED` entries from `base.apk`.
- Implement `ApkCompilerService.kt` with single-build serialization (`AtomicBoolean`), busy rejection, `MSG_CANCEL_BUILD`, `MSG_CLEANUP`, and 30s idle self-stop when unbound.
- Implement `ApkCompilerClient.kt` binding via `BIND_AUTO_CREATE`, tracking active `CompletableDeferred<CompilerBuildResult>`, completing it with an OOM/crash error on `onServiceDisconnected`, and scheduling idle unbind after 30s.

- [ ] **Step 4: Run tests to verify pass and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ApkCompilerSupportAndIpcTest" --no-daemon --no-configuration-cache`
Expected: PASS.

```bash
git add app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ app/src/test/java/com/chumpautomation/forgepal/theforge/ApkCompilerSupportAndIpcTest.kt
git commit -m "feat(compiler): add :compiler Messenger IPC service, pure-Kotlin debug keystore, and STORED APK packager"
```

---

### Task 8: 5-Stage On-Device Compiler Pipeline (`OnDeviceApkPipeline`), Installer (`ApkInstallHelper`), Gradle `.zip` Exporter (`ForgeZipExporter`) & Runner Wiring

**Files:**
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/OnDeviceApkPipeline.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ApkInstallHelper.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ForgeZipExporter.kt`
- Modify: `app/src/main/java/com/chumpautomation/forgepal/theforge/compiler/ApkCompilerService.kt`
- Modify: `app/src/main/java/com/chumpautomation/forgepal/theforge/verify/ForgeVerifyRunner.kt`
- Modify: `app/src/main/java/com/chumpautomation/forgepal/theforge/TheForgeModule.kt`
- Test: `app/src/test/java/com/chumpautomation/forgepal/theforge/OnDevicePipelineInstallExportTest.kt`

**Interfaces:**
- Consumes: `CompilerToolchainManager`, `DebugKeystoreGenerator`, `ReleaseKeystoreStore`, `ApkZipPackager`, `ApkCompilerClient`, `ByoSandboxClient`, `CompilerDiagnosticParser`, `ForgeWorkspaceStorage`, `ForgeOrchestrator`.
- Produces:
  - `OnDeviceApkPipeline.execute(request: CompilerBuildRequest, nativeLibDir: File, onProgress: (Int, Int, String, String) -> Unit, onLogLine: (String, Boolean) -> Unit): CompilerBuildResult` (with injectable `ProcessRunner`, `KotlinJavaCompilerAdapter`, `D8RunnerAdapter` for deterministic JVM testing)
  - `ApkInstallHelper.buildInstallIntent(context: Context, apkFile: File): ApkInstallAction` (`LaunchInstaller(intent)` | `RequestUnknownSources(settingsIntent)` | `Error(message)`)
  - `ForgeZipExporter.exportWorkspaceZip(storage: ForgeWorkspaceStorage, workspaceId: String, projectName: String, exportCacheDir: File): Result<File>`
  - `VerifyTransport.ON_DEVICE_COMPILER`, `VerifyTransport.BYO_REMOTE_SANDBOX` wired through `ForgeVerifyRunner` and `TheForgeModule` (plus `TheForgeModule` exposes `orchestrator`, `toolchainManager`, `byoSandboxStore`, `byoSandboxClient`, `releaseKeystoreStore`, `zipExporter`, `compilerClient`).

- [ ] **Step 1: Write failing tests for 5-stage pipeline order, real `ApkSigner`+`ApkVerifier` stage, `finally` temp cleanup, `ApkInstallHelper`, and `ForgeZipExporter`**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/OnDevicePipelineInstallExportTest.kt`:
- `onDevicePipeline_runsAll5StagesProducesVerifiedSignedApkAndCleansTempDir`: uses fake `ProcessRunner` (writing minimal `base.apk` with `STORED` `resources.arsc` + copying on `libzipalign.so` while asserting command starts with `nativeLibDir/libaapt2.so` and `nativeLibDir/libzipalign.so` + `LD_LIBRARY_PATH`), fake Kotlin/ECJ + D8 adapters writing a minimal `classes.dex`, and real `DebugKeystoreGenerator` + `ApkZipPackager` + `ApkSigner` + `ApkVerifier` -> asserts stage progress 1..5 in order, `result.success == true`, `ApkVerifier` passes on `result.apkPath`, and `<tmp>/<buildId>` is deleted afterward.
- `onDevicePipeline_cleansTempDirAndParsesDiagnosticsOnFailure`: simulates `kotlinc` stderr error -> asserts `success == false`, structured `CompilerDiagnostic` populated, and `<tmp>/<buildId>` deleted in `finally`.
- `apkInstallHelper_checksUnknownSourcesPermissionAndUsesFileProviderAuthority`: under Robolectric verifies `RequestUnknownSources` when `canRequestPackageInstalls == false` and `LaunchInstaller` with `content://${packageName}.fileprovider/...` and `FLAG_GRANT_READ_URI_PERMISSION` when `true`.
- `forgeZipExporter_producesCleanAndroidStudioZipExcludingTransientDirs`: writes workspace files + `app/build/tmp/junk.txt` -> exports `.zip` -> opens `ZipFile` asserting `settings.gradle.kts`, `app/src/main/AndroidManifest.xml` present with normalized forward slashes, no `..` entries, and `app/build/` excluded.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.OnDevicePipelineInstallExportTest" --no-daemon --no-configuration-cache`
Expected: FAIL with unresolved classes.

- [ ] **Step 3: Implement `OnDeviceApkPipeline.kt`, `ApkInstallHelper.kt`, `ForgeZipExporter.kt`, and wire `ApkCompilerService` / `ForgeVerifyRunner` / `TheForgeModule`**

- Implement the 5 stages inside `OnDeviceApkPipeline.kt` (`aapt2 compile/link` 0–25% -> read-only `DexClassLoader` `K2JVMCompiler`+Compose+`ecj` 25–60% -> in-APK `D8.run(D8Command)` 60–80% -> `ApkZipPackager` + `libzipalign.so -p -f 4` 80–92% -> `ApkSigner` v1/v2/v3 + `ApkVerifier` 92–100%), releasing `DexClassLoader` refs, deleting `<tmp>`, and invoking `System.gc()` in `finally`.
- Connect `ApkCompilerService` `MSG_START_BUILD` to `OnDeviceApkPipeline.execute(...)`.
- Add `ON_DEVICE_COMPILER` and `BYO_REMOTE_SANDBOX` to `VerifyTransport` in `ForgeVerifyRunner.kt` (optional defaulted hooks so existing 3-arg constructor stays binary-compatible).
- Update `TheForgeModule.kt` to accept optional `orchestratorDao: ForgeOrchestratorDao? = null` and `apiCredentialStore: ApiCredentialStore? = null` and instantiate `byoSandboxStore`, `byoSandboxClient`, `toolchainManager`, `releaseKeystoreStore`, `compilerClient`, `zipExporter`, `roleBackendRouter`, and `orchestrator`.

- [ ] **Step 4: Run tests to verify pass and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.OnDevicePipelineInstallExportTest" --tests "com.chumpautomation.forgepal.theforge.TheForgeUnitAndStoreTest" --no-daemon --no-configuration-cache`
Expected: PASS.

```bash
git add app/src/main/java/com/chumpautomation/forgepal/theforge/ app/src/test/java/com/chumpautomation/forgepal/theforge/OnDevicePipelineInstallExportTest.kt
git commit -m "feat(compiler): implement 5-stage on-device APK pipeline, installer helper, and Gradle zip exporter"
```

---

### Task 9: In-App Build-to-Deploy FAQ (`assets/faq_build_deploy.md`, `ForgeFaqParser.kt`, `ForgeFaqScreen.kt`)

**Files:**
- Create: `app/src/main/assets/faq_build_deploy.md`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/faq/ForgeFaqParser.kt`
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/faq/ForgeFaqScreen.kt`
- Test: `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeFaqTest.kt`

**Interfaces:**
- Consumes: `ForgePalTheme`, Android `AssetManager`, clipboard manager.
- Produces:
  - `data class FaqSection(val id: String, val title: String, val entries: List<FaqEntry>)`
  - `data class FaqEntry(val id: String, val sectionId: String, val question: String, val bodyMarkdown: String, val codeBlocks: List<String>, val tags: List<String>)`
  - `ForgeFaqParser.parse(markdown: String): List<FaqSection>`
  - `ForgeFaqParser.filter(sections: List<FaqSection>, query: String, selectedSectionId: String?): List<FaqSection>`
  - `object ForgeFaqEntryPoint { const val ROUTE = "forge_faq"; const val ARG_SECTION = "section"; fun routeFor(sectionId: String? = null): String }`
  - `@Composable fun ForgeFaqScreen(sections: List<FaqSection>, initialSectionId: String? = null, onNavigateBack: () -> Unit)`

- [ ] **Step 1: Write failing tests for FAQ asset parsing, zero leakage, search filter, and deep-link section expansion**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeFaqTest.kt` (Robolectric + Compose UI test `@Config(sdk = [36])`):
- `faqAsset_parsesAll6SectionsAndContainsZeroPersonalSandboxReferences`: loads `assets/faq_build_deploy.md` via Robolectric `context.assets`, parses via `ForgeFaqParser.parse(...)`, asserts 6 sections covering IDs `toolchain-setup`, `forge-error-loop`, `compile-signing`, `sideload-install`, `play-distribution`, `byo-cloud-sandbox`, asserts every section has >= 2 entries, and asserts text contains `https://your-sandbox.example.com` and zero occurrences of personal cloud hostnames/project IDs.
- `faqScreen_filtersBySearchQueryAndExpandsInitialSection`: renders `ForgeFaqScreen(sections, initialSectionId = "byo-cloud-sandbox")` -> asserts Section 6 entry is auto-expanded; enters `"zipalign"` into `testTag("forge_faq_search_input")` -> asserts signing/zipalign entry stays visible while unrelated entries are filtered out.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeFaqTest" --no-daemon --no-configuration-cache`
Expected: FAIL with missing asset and unresolved classes.

- [ ] **Step 3: Write `app/src/main/assets/faq_build_deploy.md`, `ForgeFaqParser.kt`, and `ForgeFaqScreen.kt`**

- Author complete, practical, step-by-step Build-to-Deploy FAQ in `app/src/main/assets/faq_build_deploy.md` with explicit section headers (`## [toolchain-setup] 1. Toolchain & Pre-Build Setup` ... `## [byo-cloud-sandbox] 6. Optional Self-Hosted Remote Cloud Sandbox (BYO)`) covering all 6 spec sections, exact commands (`zipalign -c -v 4`, `apksigner verify`, Play App Signing `.aab` workflow, self-hosted REST/SSE contract `/health`, `/sync`, `/builds`, `/events`, `/artifact`, Pairing JSON format) with generic placeholders only.
- Implement `ForgeFaqParser.kt` extracting section IDs, entries, fenced code blocks, and case-insensitive search/category filtering.
- Implement `ForgeFaqScreen.kt` with sticky search bar (`forge_faq_search_input`), category chips, expandable accordion cards, monospace command blocks with one-tap Copy button, and auto-expansion of `initialSectionId`.

- [ ] **Step 4: Run tests to verify pass and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeFaqTest" --no-daemon --no-configuration-cache`
Expected: PASS.

```bash
git add app/src/main/assets/faq_build_deploy.md app/src/main/java/com/chumpautomation/forgepal/theforge/faq/ app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeFaqTest.kt
git commit -m "feat(forge): add searchable in-app Build-to-Deploy FAQ asset, parser, and screen"
```

---

### Task 10: Live Forge Execution UI (`ForgeExecutionSheet.kt`) & Full App Navigation Wiring

**Files:**
- Create: `app/src/main/java/com/chumpautomation/forgepal/theforge/ui/ForgeExecutionSheet.kt`
- Modify: `app/src/main/java/com/chumpautomation/forgepal/theforge/ui/TheForgeScreen.kt`
- Modify: `app/src/main/java/com/example/ui/settings/SettingsHubScreen.kt`
- Modify: `app/src/main/java/com/example/ui/navigation/ForgePalNavigation.kt`
- Modify: `app/src/main/java/com/example/MainActivity.kt`
- Modify: `app/src/main/java/com/example/ForgePalApp.kt`
- Test: `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeExecutionSheetUiTest.kt`

**Interfaces:**
- Consumes: `ForgeExecutionUiState`, `ForgeOrchestrator`, `CompilerToolchainManager`, `ByoSandboxStore`, `ByoSandboxSetupDialog`, `ApkInstallHelper`, `ForgeZipExporter`, `ForgeFaqEntryPoint`, `ForgeFaqScreen`.
- Produces:
  - `@Composable fun ForgeExecutionSheet(state: ForgeExecutionUiState, onToggleAutoFix: (Boolean) -> Unit, onSelectMaxRetries: (Int) -> Unit, onSelectRoleBackend: (AgentRole, RoleBackendConfig) -> Unit, onSelectTransport: (VerifyTransport) -> Unit, onSelectSigningMode: (SigningMode) -> Unit, onPause: () -> Unit, onResume: () -> Unit, onCancel: () -> Unit, onSendSelectedDiagnostics: (Set<String>) -> Unit, onAcceptPatch: (String) -> Unit, onRejectPatch: (String) -> Unit, onInstallApk: (String) -> Unit, onExportZip: () -> Unit, onShareApk: (String) -> Unit, onPushGitHub: (() -> Unit)? = null, onOpenByoSandboxSetup: () -> Unit, onOpenFaq: (String?) -> Unit, onDismiss: () -> Unit)`
  - `ROUTE_FORGE_FAQ` in `ForgePalNavigation.kt`, wired in `MainActivity.kt` (including `isForgeFaqRoute` in `isSubRoute`)
  - Backward-compatible defaulted parameters on `TheForgeScreen` (`orchestrator`, `toolchainManager`, `byoSandboxStore`, `byoSandboxClient`, `releaseKeystoreStore`, `zipExporter`, `onOpenFaq`) and `SettingsHubScreen` (`onOpenForgeFaq`, `byoSandboxSummary`, `onOpenByoSandbox`)

- [ ] **Step 1: Write failing Compose/Robolectric UI tests for `ForgeExecutionSheet`, FAQ navigation, and `LOCAL_ONLY` unlock**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeExecutionSheetUiTest.kt`:
- `executionSheet_rendersStepperControlsDiagnosticsSelectionAndDiffActions`: renders `ForgeExecutionSheet` with sample state containing 2 `CompilerDiagnostic`s and 1 `PENDING_REVIEW` unified diff -> verifies 5 stepper labels (`Architect`, `Builder`, `Audit`, `Compile`, `Fix`), toggles `testTag("forge_autofix_toggle")`, clicks retry cap chip `testTag("forge_retry_cap_4")`, checks diagnostic 1 and taps `testTag("forge_send_selected_errors_button")` asserting callback receives only diagnostic 1's ID, and taps Accept button `testTag("forge_diff_accept_<id>")` asserting `onAcceptPatch` called.
- `theForgeScreen_allowsLocalOnlyEnableWithoutCloudKey`: selects `testTag("theforge_gate_provider_local_only")` on `TheForgeScreen`, verifies enabling without entering any cloud API key unlocks dashboard showing `LOCAL-ONLY MODE • AIR-GAPPED (LOCAL_ONLY)`.
- `mainActivity_navigatesFromSettingsAndTheForgeToFaqScreen`: uses `createAndroidComposeRule<MainActivity>()`, navigates `Settings -> Build-to-Deploy FAQ -> Back` and `Settings -> The Forge -> ? FAQ icon -> Back`, verifying `forge_faq_search_input` is displayed on both paths and bottom nav is hidden on the FAQ sub-route.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeExecutionSheetUiTest" --no-daemon --no-configuration-cache`
Expected: FAIL with unresolved `ForgeExecutionSheet` and missing tags.

- [ ] **Step 3: Implement `ForgeExecutionSheet.kt` and wire `TheForgeScreen.kt`, `SettingsHubScreen.kt`, `ForgePalNavigation.kt`, `MainActivity.kt`, and `ForgePalApp.kt`**

- Implement `ForgeExecutionSheet.kt`: 5-step stepper (`Architect -> Builder -> Audit -> Compile -> Fix`), live `%` + elapsed timer, role backend selector pills, **Run Compile Errors Through Loop** switch (`forge_autofix_toggle`) + `0..5` cap chips (`forge_retry_cap_0`..`5`), transport & signing pickers, monospace streaming console (`jetbrains_mono.ttf`) with auto-scroll + Copy/Save Log, token/USD telemetry strip, filterable selectable `CompilerDiagnostic` cards + **"Send Selected Errors to Patcher Agent"** (`forge_send_selected_errors_button`), `SwipeToDismissBox` syntax-colored `UnifiedDiffCard` with accessible Accept/Reject buttons, and completion bar (**Install APK**, **Export Gradle `.zip`**, **Share APK**, **Push to GitHub**).
- Update `TheForgeScreen.kt`: keep `ForgeProvider.AI_STUDIO` as default selected provider on `AirGapGateContent` (preserving `TheForgeScreenUiTest`!), add `ForgeProvider.LOCAL_ONLY` chip allowing unlock without cloud keys, add top-bar `?` FAQ icon (`theforge_open_faq_button`), Toolchain status / download / offline import card, BYO Sandbox setup button, and **Launch Multi-Agent Execution** opening `ForgeExecutionSheet`.
- Update `SettingsHubScreen.kt`: add **"Build-to-Deploy FAQ"** card (`settings_open_forge_faq`) and **"BYO Remote Cloud Sandbox"** card (`settings_open_byo_sandbox`) with default no-op lambdas.
- Update `ForgePalNavigation.kt`, `MainActivity.kt` (`isForgeFaqRoute` added to `isSubRoute`, `ForgeFaqScreen` route with optional `section` arg, `ByoSandboxSetupDialog` wired), and `ForgePalApp.kt` (pass `database.forgeOrchestratorDao()` and `credentialStore` into `TheForgeModule`).

- [ ] **Step 4: Run Task 10 + existing navigation/Forge UI tests and commit**

Run: `./gradlew :app:testDebugUnitTest --tests "com.chumpautomation.forgepal.theforge.ForgeExecutionSheetUiTest" --tests "com.chumpautomation.forgepal.theforge.TheForgeScreenUiTest" --tests "com.chumpautomation.forgepal.theforge.TheForgeMainActivityNavigationTest" --tests "com.example.NavigationAndStreamingScrollTest" --no-daemon --no-configuration-cache`
Expected: PASS.

```bash
git add app/src/main/java/com/chumpautomation/forgepal/theforge/ui/ app/src/main/java/com/example/ui/ app/src/main/java/com/example/MainActivity.kt app/src/main/java/com/example/ForgePalApp.kt app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeExecutionSheetUiTest.kt
git commit -m "feat(ui): add ForgeExecutionSheet, FAQ routes, and LOCAL_ONLY/BYO sandbox wiring"
```

---

### Task 11: Multi-Point Self-Audit, Zero-Leakage Verification & Full Regression Build

**Files:**
- Create: `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeSelfAuditTest.kt`

**Interfaces:**
- Consumes: Entire `app/src/main/` source tree, `AndroidManifest.xml`, `assets/faq_build_deploy.md`, all unit/Robolectric tests.
- Produces: Automated permanent guardrail test `ForgeSelfAuditTest.kt` plus verified `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug` outputs.

- [ ] **Step 1: Write `ForgeSelfAuditTest.kt` encoding the 6-point spec audit checklist**

Create `app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeSelfAuditTest.kt` verifying:
- `audit_zeroChmodOrSetExecutableInMainSources`: scans `app/src/main/java` for `chmod` / `setExecutable(true)` and asserts 0 matches.
- `audit_manifestDeclaresIsolatedCompilerLargeHeapExtractNativeLibsAndFileProvider`: parses `app/src/main/AndroidManifest.xml` asserting `android:process=":compiler"`, `android:exported="false"`, `android:largeHeap="true"`, `android:extractNativeLibs="true"`, `REQUEST_INSTALL_PACKAGES`, `FileProvider`, and `networkSecurityConfig`.
- `audit_zeroPersonalSandboxReferencesInRepoSourcesAndAssets`: scans `app/src/main/` and `app/src/test/` (excluding this regex literal itself via split string) confirming zero personal Cloud Run domain or GCP project ID strings.

- [ ] **Step 2: Run full unit/Robolectric test suite and debug APK build**

Run:
```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon --no-configuration-cache
```
Expected: `BUILD SUCCESSFUL` with 100% of existing + new tests passing and `app/build/outputs/apk/debug/app-debug.apk` produced.

- [ ] **Step 3: Run shell security/leakage audit across `/home/antigravity/ForgePal` and check outer repo cleanliness**

Run:
```bash
! rg -n "chmod|setExecutable\(true\)" /home/antigravity/ForgePal/app/src/main/
! rg -i "<personal-sandbox-domain>|<personal-gcp-project-id>" /home/antigravity/ForgePal/
git -C /home/antigravity status --short
```
Expected: Both `rg` checks return 0 matches, and outer `/home/antigravity` repo has zero tracked/untracked ForgePal pollution.

- [ ] **Step 4: Commit audit test**

```bash
git add app/src/test/java/com/chumpautomation/forgepal/theforge/ForgeSelfAuditTest.kt
git commit -m "test(forge): add automated multi-point self-audit guardrail suite"
```
