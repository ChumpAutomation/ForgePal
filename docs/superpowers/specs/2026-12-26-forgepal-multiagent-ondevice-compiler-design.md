# ForgePal Multi-Agent Execution & Bundled On-Device APK Compiler — Design Specification

**Date:** 2026-12-26  
**Repository:** `/home/antigravity/ForgePal` (baseline v19.0, commit `a95833d`)  
**Status:** Ready for User Approval (Builder Check Completed)  
**Selected Architecture:** Combined Approach 1 (Pre-DEXed On-Device `:compiler` + Room v5 `ForgeOrchestrator`) + Approach 3 (Optional End-User BYO Remote Cloud Sandbox Escalation)

---

## 1. Intent, Why, and User Outcomes

ForgePal v19.0 already ships a working chat shell, local `llama.cpp` GGUF inference (`LocalLlamaEngine`), BYOK cloud profiles (`ApiCredentialStore` + `ModelProviderRouter`), and an initial "The Forge" workspace prototype (`com.chumpautomation.forgepal.theforge.*`) that delegates builds exclusively to Termux (`RUN_COMMAND`), GitHub Actions, or pasted logs.

The goal of this project is to make **ForgePal a seamless, self-contained mobile Android app builder**:
1. **Multi-Agent Execution inside The Forge:** Deterministic, resumable, checkpointed orchestration (`Architect -> Builder -> Static & Dependency Auditor -> Compile -> Auto-Fix Loop`) with per-role model routing (local GGUF, LAN OpenAI-compatible node, or BYOK cloud endpoint), toggleable auto-fix loop (`0..5` retries), structured diagnostics, and swipe-to-accept unified diffs.
2. **Bundled On-Device APK Compiler (`:compiler` Process):** Compile, DEX, align, sign, and sideload-install Kotlin/Compose Android apps completely on-device on ARM64 Android 10–16+ devices without requiring Termux.
3. **Optional End-User BYO Remote Cloud Sandbox Escalation:** When a project exceeds on-device toolchain scope (e.g., `ksp`, Room, Hilt, NDK, multi-module Gradle, or Play App Signing `.aab`), let the user optionally escalate to **their own** self-hosted remote sandbox configured with simple inputs—while preserving `.zip` Gradle export, Termux staging, and GitHub push.
4. **In-App Build-to-Deploy FAQ:** A searchable end-to-end guide embedded in ForgePal covering toolchain setup, multi-agent loop controls, debug vs. release signing, sideloading, Play Store distribution, and self-hosted remote sandbox setup.

---

## 2. Goals, Non-Goals, and Anti-Goals

### Goals
- Execute a deterministic 4-stage multi-agent pipeline (`ARCHITECT`, `BUILDER`, `AUDITOR`, optional `COMPILE` + `PATCHER` loop) directly against the active Forge workspace (`filesDir/theforge_workspaces/<id>/tree/`), persisting Room v5 checkpoints after every stage and generated file so interrupted runs resume cleanly.
- Support per-role backend selection across `LocalGguf`, `LanOpenAi`, and `ByokCloud` while honoring existing Air-Gap / Hybrid gating (`ForgeIsolatedStore`) and spend visibility.
- Provide a toggleable **Run Compile Errors Through Loop** switch (`enableAutoFixLoop`, default `true`), configurable retry cap (`maxAutoFixRetries`, range `0..5`, default `3`), and manual **"Send Selected Errors to Patcher Agent"** workflow when paused or disabled.
- Package Play-Store-compliant ARM64 Bionic native tools (`libaapt2.so`, `libzipalign.so`, plus required shared `.so` dependencies) in `app/src/main/jniLibs/arm64-v8a/` with `android:extractNativeLibs="true"`, executing strictly from `applicationInfo.nativeLibraryDir`.
- Download and SHA-256 verify on-demand toolchain artifacts (`android.jar`, Kotlin stdlib, pre-DEXed `kotlinc`, Compose compiler plugin, Eclipse ECJ, `d8`) via resumable `WorkManager` worker into `filesDir/toolchain/<version>/`, with read-only permissions for Android 14–16+ DCL compliance, plus offline `.zip` toolchain bundle import.
- Run compilation inside `ApkCompilerService` (`android:process=":compiler"`, `android:largeHeap="true"`, `Messenger` IPC) with a 5-stage pipeline (`aapt2 compile/link` -> `kotlinc` + Compose + `ecj` -> `D8.run` -> package + `libzipalign.so -p -f 4` -> in-process `ApkSigner` v1/v2/v3), releasing classloaders and cleaning temp files between builds.
- Enable one-tap APK install via `FileProvider` + `REQUEST_INSTALL_PACKAGES` and one-tap `.zip` Gradle project export.
- Offer an optional, unconfigured-by-default **BYO Remote Cloud Sandbox** transport (`Server URL` + `API Token` + optional `Paste Pairing JSON` + `Test Connection`) for end users who host their own Gradle build server.
- Embed a searchable Build-to-Deploy FAQ (`ForgeFaqScreen.kt` backed by `app/src/main/assets/faq_build_deploy.md`) accessible from both The Forge and Settings Hub.

### Non-Goals
- Running full Gradle, `ksp`, Room, Hilt, Kapt, or NDK/CMake inside the on-device `:compiler` process (those escalate to BYO Remote Cloud Sandbox, `.zip` Android Studio export, GitHub Actions, or Termux).
- Compiling on-device on non-ARM64 ABIs (`armeabi-v7a`, `x86`, `x86_64`); those devices keep full multi-agent generation plus BYO Remote Cloud Sandbox / `.zip` / Termux / GitHub export and show a clear notice instead of crashing.
- Replacing or breaking ForgePal's existing Chat, Models, Personas, Voice, Local API Server, or Termux/GitHub workflows.
- Providing a hosted shared cloud build backend or pre-provisioned credentials inside ForgePal.

### Anti-Goals (Failure Even If It Compiles)
- **Zero Personal Sandbox Leakage:** NEVER hardcode, pre-fill, test against, or mention any personal cloud URL, GCP project ID, service name, or token (specifically no personal Cloud Run hostnames or project IDs anywhere in ForgePal code, defaults, tests, assets, or docs).
- **Zero SELinux / W^X Violations:** Zero `chmod +x` (or `setExecutable(true)`) calls on any file inside `filesDir` or `cacheDir`. All executed native binaries live strictly inside `applicationInfo.nativeLibraryDir`.
- **Zero Writable DCL Files:** Never load a writable `.jar` or `.dex` with `DexClassLoader` / `PathClassLoader` on Android 14–16+ (`targetSdk = 37`). Every downloaded/imported toolchain archive must call `file.setReadOnly()` before loading.
- **No Silent Cloud Egress:** Cloud endpoints (BYOK LLMs, GitHub push, BYO Remote Sandbox) must remain blocked whenever `ForgeIsolatedStore.gateState` is disabled or unaccepted (`AIR_GAP_BLOCKED`). LAN OpenAI-compatible nodes are allowed only when explicitly assigned by the user and restricted to loopback / RFC1918 / `.local` hosts when Air-Gap LAN mode is active.
- **No Forced Termux Dependency:** Users on ARM64 devices must be able to go from prompt -> Kotlin/Compose source -> signed APK -> installed app without installing Termux.
- **No Unrecoverable Loss of Diagnostics:** Build logs, structured diagnostics, and patch history must persist in Room/workspace storage so navigating away never erases them.

---

## 3. Existing Codebase Baseline & Integration Points

Inspected directly in `/home/antigravity/ForgePal`:

| Area | Existing File / Symbol | Baseline Behavior & Integration Note |
|---|---|---|
| App config | `app/build.gradle.kts` | `namespace = "com.example"`, `applicationId = "com.aistudio.forgepal.xkmrqv"`, `minSdk = 26`, `targetSdk = 37`, `compileSdk = 37`, `versionCode = 19`, `versionName = "19.0"`, `abiFilters = [arm64-v8a, armeabi-v7a, x86, x86_64]`, `JavaVersion.VERSION_11`, `compose = true`, `buildConfig = true`, KSP + Room `2.7.0`. Keep existing `signingConfigs` untouched (per file comment). |
| Manifest | `app/src/main/AndroidManifest.xml` | Has `INTERNET`, `ACCESS_NETWORK_STATE`, `RECORD_AUDIO`, `FOREGROUND_SERVICE*`, `POST_NOTIFICATIONS`, `com.termux.permission.RUN_COMMAND`. Missing `REQUEST_INSTALL_PACKAGES`, `android:extractNativeLibs="true"`, `android:largeHeap="true"`, `ApkCompilerService`, and `FileProvider`. |
| App container | `com.example.ForgePalApp` / `AppContainer` | Initializes Room DB, `LocalLlamaEngine`, `ApiCredentialStore`, `ModelProviderRouter`, `GitHubCredentialStore`, `VoiceSessionManager`, `LocalApiServer`, and lazy `TheForgeModule`. Needs a multi-process guard in `onCreate()` so `:compiler` does not spin up DB/LLM/servers, and needs `database` + `credentialStore` passed into `TheForgeModule`. |
| Database | `com.example.data.local.ForgePalDatabase` | `forgepal.db`, currently **version 4** (`MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`), 6 entities. Add **`MIGRATION_4_5`** (version 5) for orchestrator tables. |
| Credentials & Encryption | `com.example.core.security.ApiCredentialStore` | Contains `AndroidKeystoreCipher` (hardware-backed AES-256-GCM) and `ProviderPreset.LOCAL_OPENAI` (`http://127.0.0.1:11434/v1`). Reuse `AndroidKeystoreCipher` for `ByoSandboxStore` and release keystore password storage. |
| Existing Forge Contracts | `com.chumpautomation.forgepal.theforge.ForgeContracts.kt` | Defines `ForgeContract`, `ForgeFileSpec`, `ForgeDependencySpec`, `CompilerErrorDiagnostic`, `ForgeWorkspacePaths`, `VerificationTransport`, `WorkspaceMeta`, `ForgeJsonCodec`. Reuse and extend compatibly (do not fork competing contract files). |
| Existing Forge Storage | `ForgeWorkspaceStorage.kt` | Atomic UTF-8 writes under `filesDir/theforge_workspaces/<id>/tree/`, `workspace_meta.json`, `contracts.json`, `build_errors.log`. Keep intact for compatibility with existing tests, Termux staging, and GitHub push. |
| Existing Gate / Cloud | `ForgeIsolatedStore.kt`, `ForgeCloudClient.kt` | Air-Gap / Hybrid gate (`EncryptedSharedPreferences`) + `AirGapBoundaryInterceptor` + AI Studio & OpenRouter clients. Reuse gate checks across all outbound roles and BYO sandbox calls. |
| Existing Verify Runner | `ForgeVerifyRunner.kt` | Supports `TERMUX_LOCAL`, `GITHUB_ACTIONS`, `PASTED_LOG`. Extend `VerifyTransport` with `ON_DEVICE_COMPILER` and `BYO_REMOTE_SANDBOX` (and mirror in `VerificationTransport` in `ForgeContracts.kt`). |
| Navigation & UI | `ForgePalNavigation.kt`, `MainActivity.kt`, `TheForgeScreen.kt`, `SettingsHubScreen.kt` | `ROUTE_THE_FORGE = TheForgeEntryPoint.ROUTE`. Add `ForgeFaqScreen` route (`ROUTE_FORGE_FAQ`) linked from both `TheForgeScreen` and `SettingsHubScreen`; add `isForgeFaqRoute` to `isSubRoute` in `MainActivity`. All new parameters added to `TheForgeScreen` and `SettingsHubScreen` carry default values so existing test suites (`TheForgeTest.kt`, `ForgeModuleRobolectricTest.kt`, `NavigationAndStreamingScrollTest.kt`, `Stage10FullIntegrationTest.kt`) compile and pass unchanged. Launch `ForgeExecutionSheet` from `TheForgeScreen`. |
| Gradle versions | `gradle/libs.versions.toml` | `agp = 9.1.1`, `kotlin = 2.4.21`, `composeBom = 2026.06.01`, `room = 2.7.0`, `workRuntime = 2.10.1`, `okhttp = 4.10.0`, `ktor = 2.3.12`, `kotlinxSerialization = 1.8.1`, `llamacppKotlin = 0.5.3`, `robolectric = 4.16.1`. |

---

## 4. Approaches Considered & User Selection

1. **Approach 1 — Pre-DEXed On-Device `:compiler` + Room v5 `ForgeOrchestrator`:**
   - Packages Bionic ARM64 `libaapt2.so` + `libzipalign.so` in `jniLibs/arm64-v8a/`, downloads & verifies read-only pre-DEXed compiler JARs (`kotlinc`, Compose plugin, Eclipse `ecj`, `d8`) + `android.jar` + `kotlin-stdlib.jar`, links `apksig` in-process, compiles in isolated `:compiler` process without Termux, and uses Room v5 checkpoints.
   - *Trade-off:* Zero Termux needed and fast for Kotlin/Compose apps, but cannot run full Gradle/KSP/Room/Hilt/NDK/`.aab` builds directly on-device.
2. **Approach 2 — Embedded Termux/Linux PRoot Wrapper:**
   - Bundles or automates a full Linux/Gradle userspace inside the app.
   - *Trade-off:* Fails Play Store W^X/SELinux compliance expectations, inflates APK size massively, and is fragile across Android 10–16+. Rejected.
3. **Approach 3 — Optional BYO Remote Cloud Sandbox Escalation:**
   - Connects ForgePal over HTTPS to a user-owned, self-hosted Gradle build server (delta sync + SSE logs + chunked APK download) for projects that require full Gradle/KSP/Room/Hilt/NDK/`.aab`.
   - *Trade-off:* Handles every heavy Android project cleanly, but requires the user to deploy their own server when they need Gradle-only features.

**User Decision (2026-12-26):** **Combined Approach 1 + 3**, with a strict requirement for **seamless end-user operation**, **no use of the author's existing cloud sandbox**, and **simple inputs so end users can build and connect their own remote sandbox** if they want one.

---

## 5. System Architecture Overview

```mermaid
flowchart TD
    UI["TheForgeScreen & ForgeExecutionSheet"] --> ORCH["ForgeOrchestrator (Main Process)"]
    FAQ["ForgeFaqScreen (assets/faq_build_deploy.md)"] -. linked from .-> UI
    SETTINGS["SettingsHubScreen"] -. linked from .-> FAQ
    SETTINGS -. BYO sandbox config .-> BYO_UI["ByoSandboxSetupDialog"]

    ORCH --> DB["ForgePalDatabase v5 (forge_runs, forge_stage_checkpoints, forge_patches)"]
    ORCH --> WS["ForgeWorkspaceStorage (theforge_workspaces/<id>/tree/)"]
    ORCH --> ROUTER["ForgeRoleBackendRouter"]
    ROUTER --> LOCAL["LocalLlamaEngine (GGUF, concurrency=1)"]
    ROUTER --> LAN["LAN OpenAI-Compat Node (RFC1918/loopback/.local)"]
    ROUTER --> CLOUD["ByokCloud (ForgeCloudClient / ApiCredentialStore)"]

    ORCH --> COMP_DISP{"Verify / Compile Transport"}
    COMP_DISP -- "Primary (ARM64 Kotlin/Compose)" --> IPC["Messenger IPC -> ApkCompilerService (:compiler, largeHeap)"]
    COMP_DISP -- "Escalation (Gradle/KSP/Room/Hilt/.aab)" --> BYO["ByoSandboxClient (User URL + Token, empty by default)"]
    COMP_DISP -- "Fallback" --> FALLBACK["Termux / GitHub Actions / Pasted Log / .zip Export"]

    IPC --> PIPE["OnDeviceApkPipeline (5 stages)"]
    PIPE --> NATIVE["nativeLibraryDir (libaapt2.so, libzipalign.so + Bionic .so deps)"]
    PIPE --> TC["filesDir/toolchain/<ver>/ (read-only android.jar, kotlin-stdlib, pre-DEXed kotlinc/compose/ecj/d8)"]
    PIPE --> APKSIG["In-APK com.android.tools.build:apksig (v1/v2/v3)"]
    PIPE --> APK["Signed APK -> ApkInstallHelper (FileProvider + REQUEST_INSTALL_PACKAGES)"]
    BYO --> APK
```

### 5.1 Multi-Process Guard (`ForgePalApp.kt`)
Because `ApkCompilerService` runs in `android:process=":compiler"`, Android instantiates `ForgePalApp.onCreate()` inside `:compiler` as well.
- Detect the current process via `Application.getProcessName()` (available on `minSdk = 28+`; for `minSdk = 26–27` fallback to reading `/proc/self/cmdline` trimmed of `\u0000` — **builder call**).
- If `processName.endsWith(":compiler")`:
  - Install `CrashReporter.install(this)` only (so `:compiler` crashes still appear in Diagnostics).
  - Skip initializing `AppContainer`, Room DB, `LocalLlamaEngine`, `ModelDownloadWorker` seeding, `VoiceSessionService`, and `LocalApiServer`.
- Keep `AppContainer.container` accessible only in the main process (assert non-compiler process if accessed accidentally).
- Update `AppContainer.theForgeLazy` to pass `database.forgeOrchestratorDao()` and `credentialStore` into `TheForgeModule`.

---

## 6. Part 1 — Multi-Agent Project Orchestration (`com.chumpautomation.forgepal.theforge.orchestrator.*`)

### 6.1 Room v5 Schema & Persistence (`MIGRATION_4_5`)
Add three entities to `ForgePalDatabase` (bump `version` from `4` to `5`, add `MIGRATION_4_5` without destructive fallback):

1. **`ForgeRunEntity` (`tableName = "forge_runs"`)**
   - `runId: String` (PK, UUID)
   - `workspaceId: String` (indexed)
   - `projectName: String`
   - `userPrompt: String`
   - `currentStage: String` (`ARCHITECT`, `BUILDER`, `AUDITOR`, `COMPILE`, `FIX`, `COMPLETED`, `FAILED`, `PAUSED`, `CANCELLED`)
   - `status: String` (`RUNNING`, `PAUSED_FOR_REVIEW`, `PAUSED_BY_USER`, `SUCCEEDED`, `FAILED`, `CANCELLED`)
   - `enableAutoFixLoop: Boolean` (default `true`)
   - `maxAutoFixRetries: Int` (range `0..5`, default `3`)
   - `retryCount: Int` (default `0`)
   - `roleConfigJson: String` (serialized `Map<AgentRole, RoleBackendConfig>`)
   - `verifyTransport: String` (`ON_DEVICE_COMPILER`, `BYO_REMOTE_SANDBOX`, `TERMUX_LOCAL`, `GITHUB_ACTIONS`, `PASTED_LOG`)
   - `signingMode: String` (`DEBUG_AUTO`, `RELEASE_USER_KEYSTORE`)
   - `totalPromptTokens: Long`
   - `totalCompletionTokens: Long`
   - `estimatedCostUsd: Double`
   - `outputApkPath: String?`
   - `lastErrorSummary: String?`
   - `createdAtEpochMs: Long`
   - `updatedAtEpochMs: Long`

2. **`ForgeCheckpointEntity` (`tableName = "forge_stage_checkpoints"`)**
   - `checkpointId: String` (PK)
   - `runId: String` (indexed, FK -> `forge_runs.runId` ON DELETE CASCADE)
   - `stage: String`
   - `stepKey: String` (e.g., `"manifest"`, `"file:app/src/main/java/..."`, `"audit:wave-1"`, `"compile:attempt-1"`)
   - `status: String` (`PENDING`, `RUNNING`, `DONE`, `FAILED`, `SKIPPED`)
   - `backendLabel: String` (e.g., `"Local GGUF · qwen3"`, `"LAN · 192.168.1.40"`, `"Cloud · OpenRouter"`)
   - `promptTokens: Long`
   - `completionTokens: Long`
   - `estimatedCostUsd: Double`
   - `payloadJson: String` (serialized stage output, structured `CompilerDiagnostic` list, or compiler output tail)
   - `updatedAtEpochMs: Long`
   - Unique index on `(runId, stage, stepKey)` for idempotent upserts on resume.

3. **`ForgePatchEntity` (`tableName = "forge_patches"`)**
   - `patchId: String` (PK)
   - `runId: String` (indexed, FK -> `forge_runs.runId` ON DELETE CASCADE)
   - `attemptNumber: Int`
   - `targetFilePath: String`
   - `unifiedDiff: String`
   - `rationale: String`
   - `diagnosticsJson: String` (list of `CompilerDiagnostic` IDs/entries addressed)
   - `status: String` (`PENDING_REVIEW`, `ACCEPTED`, `REJECTED`, `APPLY_FAILED`)
   - `createdAtEpochMs: Long`
   - `resolvedAtEpochMs: Long?`

4. **`ForgeOrchestratorDao`**
   - Reactive `Flow` queries for active run, checkpoints for run, patches for run, and run history per workspace.
   - Atomic upsert helpers for stage transitions, token/cost accumulation, and patch acceptance state.

> **Builder call — Log retention:** Store structured diagnostics and concise compiler stdout/stderr tails (capped at 64 KB per checkpoint row) in SQLite, while writing the full raw log to `filesDir/theforge_workspaces/<id>/build_errors.log` so existing `ForgeWorkspaceStorage.loadBuildErrors()` stays fast and SQLite rows never hit CursorWindow limits.

### 6.2 Per-Role Backend Routing (`ForgeRoleBackendRouter.kt`)
Define `AgentRole`:
- `ARCHITECT`
- `BUILDER`
- `AUDITOR`
- `PATCHER`

Define sealed `RoleBackendConfig` (`@Serializable`):
- `LocalGguf(modelId: String? = null, maxTokens: Int = 4096, temperature: Float = 0.25f)`
  - Routes through `LocalLlamaEngine` (reusing `TheForgeModule`'s model loader logic, serialized with a `Mutex` so concurrency is strictly `1`).
- `LanOpenAi(baseUrl: String, modelId: String, apiKeyAlias: String? = null, maxTokens: Int = 4096, temperature: Float = 0.2f)`
  - OpenAI-compatible `/v1/chat/completions` client configured with `.followRedirects(false)` on its `OkHttpClient` to prevent redirect-based egress.
  - Enforces **Air-Gap LAN policy**: reuses `ApiCredentialStore.isLocalOrLanUrl` plus a dedicated `LanHostValidator` (with DNS resolution check rejecting public IPs, IPv6-mapped IPv4 public literals, and non-local hosts) so `LanOpenAi` is allowed **only** when the host resolves strictly to loopback (`127.0.0.1`, `::1`, `localhost`), RFC1918 private IPv4 (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`), link-local, or `.local` mDNS hostname.
  - **Builder call — Android Network Security Config for RFC1918 LAN HTTP:** Android's `<domain-config>` XML does not support CIDR/IP wildcards, so `http://192.168.x.y:11434/v1` would fail with `CLEARTEXT communication not permitted` under default `targetSdk = 37`. Add `app/src/main/res/xml/network_security_config.xml` (referenced via `android:networkSecurityConfig="@xml/network_security_config"`) permitting cleartext at the OS socket layer while strictly enforcing **HTTPS-only for all non-loopback / non-RFC1918 / non-`.local` URLs** at the URL validator and OkHttp interceptor layer across `ApiCredentialStore`, `ForgeRoleBackendRouter`, `ForgeCloudClient`, and `ByoSandboxStore`.
  - Optional API key is read from `ApiCredentialStore` or `ForgeIsolatedStore` (never stored in `roleConfigJson` plaintext).
- `ByokCloud(source: CloudSource, profileId: String? = null, modelIdOverride: String? = null, maxTokens: Int = 4096, maxCostUsdPerRun: Double? = null)`
  - `CloudSource.FORGE_AI_STUDIO` / `CloudSource.FORGE_OPENROUTER`: delegates to `ForgeCloudClient` (already protected by `AirGapBoundaryInterceptor`).
  - `CloudSource.API_PROFILE`: delegates to a selected `ApiProfile` from `ApiCredentialStore` (using its `baseUrl`, encrypted `apiKey`, and `inputPricePer1MUsd` / `outputPricePer1MUsd` for real cost telemetry). Guarded by the **same** Hybrid Air-Gap check (`gate.isHybridActive && gate.activeProvider != ForgeProvider.LOCAL_ONLY`) so disabling The Forge or staying in `LOCAL_ONLY` blocks all cloud calls immediately.
  - Enforces optional `maxCostUsdPerRun` spend cap before dispatching each request; if projected/current cost exceeds cap, transitions run to `PAUSED_FOR_REVIEW` with a clear spend-limit message.
- **Builder call — 100% Offline `LOCAL_ONLY` Operation:** Enabling The Forge with `ForgeProvider.LOCAL_ONLY` unlocks `TheForgeScreen` and `ForgeExecutionSheet` for offline `LocalGguf`, `LanOpenAi` (loopback/RFC1918/`.local` only), `ON_DEVICE_COMPILER`, `.zip` export, and APK sideload install without requiring any cloud API key. `ByokCloud`, `GitHubPushClient` (also require `gate.activeProvider != ForgeProvider.LOCAL_ONLY` in `TheForgeModule.pushWorkspaceTree`), and non-LAN `BYO_REMOTE_SANDBOX` remain strictly blocked behind Hybrid cloud opt-in.

Every backend returns a unified `RoleCompletionResult(text, promptTokens, completionTokens, estimatedCostUsd, backendLabel)` (estimating tokens via `chars / 4` when a server omits `usage` — **builder call**).

### 6.3 Pipeline Stages (`ForgeOrchestrator.kt`)
Runs on `Dispatchers.IO`, emits immutable `StateFlow<ForgeExecutionUiState>`, and supports `startRun()`, `resumeRun(runId)`, `pauseRun()`, `cancelRun()`, `sendSelectedDiagnosticsToPatcher(runId, diagnosticIds)`, `acceptPatch(patchId)`, and `rejectPatch(patchId)`.

#### Stage 1 — Architect & File Planner (`ARCHITECT`)
- Produces strict JSON matching `ForgeContract` (reusing `ForgeJsonCodec.parseContract`, adding optional defaults `minSdk: Int = 26`, `targetSdk: Int = 36`, `applicationId: String? = null`, `composeEnabled: Boolean = true` — **builder call** keeping `schemaVersion = 1` backwards-compatible via default values).
- Runs **deterministic scaffold enforcement** after parsing: ensures `AndroidManifest.xml`, `app/src/main/res/values/strings.xml`, `app/src/main/res/values/themes.xml`, `settings.gradle.kts`, `build.gradle.kts`, and `app/build.gradle.kts` exist in the manifest (even when building on-device, so `.zip` export always produces a valid Android Studio project).
- Saves `contracts.json` in `ForgeWorkspaceStorage` and upserts Room checkpoint `(stage="ARCHITECT", stepKey="manifest")`.
- If JSON validation fails, retries once with the validation error feedback before marking `FAILED` and checkpointing the raw response.

#### Stage 2 — Builder Agents (`BUILDER`)
- Performs a topological sort of `contract.files` using `dependsOn` (detecting cycles and failing clearly with the cycle path).
- Groups files into dependency waves. Files marked `ARCHITECT_CRITICAL` run first so `FREE_BULK` files see their exact `exports` / signatures (matching existing `ForgeContract.dependencySignatureContextFor()`).
- Wave concurrency:
  - `LocalGguf`: strictly sequential (`concurrency = 1`).
  - `LanOpenAi` / `ByokCloud`: up to `3` concurrent coroutines via `Semaphore(3)`.
- On resume: skips any file whose checkpoint is already `DONE` AND whose file exists and is non-empty under `tree/`.
- Strips accidental markdown fences, validates safe relative path via `ForgeWorkspacePaths.resolveTreeFile()`, writes atomically through `ForgeWorkspaceStorage.writeProjectFile()`, and updates both Room checkpoint and token/cost totals immediately after each file.

#### Stage 3 — Static & Dependency Auditor (`AUDITOR`)
- **Step 3a — Deterministic `StaticProjectAuditor` (zero LLM cost, runs first):**
  - Parses all `.xml` files (manifest, strings, layouts, themes) using `XmlPullParser` / XXE-hardened `DocumentBuilderFactory` (`disallow-doctype-decl = true`).
  - Checks Kotlin/Java package declarations against file paths and flags missing imports for common Compose/Android symbols.
  - Checks `AndroidManifest.xml` for missing `LAUNCHER` activity, undeclared permissions inferred from API calls (`INTERNET`, `CAMERA`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`), and invalid `package` / `applicationId` references.
  - Detects **Compose / SDK / toolchain compatibility** and flags **full-Gradle-only features** (`ksp(`, `kapt(`, `hilt`, `androidx.room`, `externalNativeBuild`, `cmake`, `ndk`, third-party Maven libraries not bundled in the on-device toolchain). When detected and transport is `ON_DEVICE_COMPILER`, emits a structured `WARNING` / `ESCALATION_RECOMMENDED` diagnostic offering one-tap escalation to **BYO Remote Cloud Sandbox** or **Export Gradle `.zip`**.
- **Step 3b — Auditor Agent (LLM pass):**
  - Receives the deterministic findings + file index + `contracts.json`.
  - Outputs either `{"status":"PASS"}` or targeted unified diffs for critical issues (saved as `ForgePatchEntity` rows, auto-applied during Audit only if clean syntax and user opted into autonomous run, otherwise surfaced as `PENDING_REVIEW` — **builder call:** default to auto-applying Auditor fixes only when `enableAutoFixLoop == true` and flagging them clearly in the diff history so users can inspect/revert).

#### Stage 4 — Optional Compiler & Auto-Fix Loop (`COMPILE` & `FIX`)
- Invokes the selected verification transport:
  1. `ON_DEVICE_COMPILER` (primary on ARM64 via `ApkCompilerService` Messenger IPC)
  2. `BYO_REMOTE_SANDBOX` (optional user-hosted server via `ByoSandboxClient`)
  3. `TERMUX_LOCAL` / `GITHUB_ACTIONS` / `PASTED_LOG` (existing `ForgeVerifyRunner`)
- Parses raw compiler stdout/stderr through `CompilerDiagnosticParser` into structured diagnostics:
  - Reuse `CompilerErrorDiagnostic` from `ForgeContracts.kt` with `typealias CompilerDiagnostic = CompilerErrorDiagnostic` (fields: `filePath`, `line`, `column`, `severity`, `message`, `rawLine`) plus a deterministic `id` helper so existing code keeps compiling cleanly.
  - Supports formats from: `aapt2` (`path:line: error: ...`), `kotlinc` (`e: file:///.../Foo.kt:12:5 ...` and `Foo.kt:12:5: error: ...`), Eclipse `ecj` (`1. ERROR in /.../Foo.java (at line 12)`), `d8`, and Gradle (`e: ...`, `FAILURE: Build failed with an exception`).
- Loop control behavior:
  - If build succeeds (`exitCode == 0` / APK produced): mark run `SUCCEEDED`, record `outputApkPath`, surface **Install APK** and **Export Gradle `.zip`**.
  - If build fails AND `enableAutoFixLoop == true` AND `retryCount < maxAutoFixRetries`:
    - Group `ERROR` diagnostics by `filePath` (prioritizing up to 5 files / capped snippet context per request).
    - Invoke `PATCHER` role asking for **strict unified diffs (`--- a/...`, `+++ b/...`, `@@ ... @@`)** only.
    - Validate & parse diffs using `UnifiedDiffEngine` (path traversal guard via `ForgeWorkspacePaths.resolveTreeFile()`, context-line matching with ±3-line fuzz fallback, atomic write).
    - Record `ForgePatchEntity` rows, increment `retryCount`, checkpoint, and re-run Stage 4 compile.
    - If `UnifiedDiffEngine` fails to apply a hunk cleanly or `PATCHER` returns malformed output, mark patch `APPLY_FAILED` and pause (`PAUSED_FOR_REVIEW`) with diagnostics instead of corrupting files.
  - If build fails AND (`enableAutoFixLoop == false` OR `retryCount >= maxAutoFixRetries` OR user paused):
    - Halt immediately in `PAUSED_FOR_REVIEW` / `FAILED`.
    - Surface all structured `CompilerDiagnostic` cards with checkboxes and a **"Send Selected Errors to Patcher Agent"** action.
    - Patches generated manually enter `PENDING_REVIEW` so the user reviews them via the **swipe-to-accept unified diff viewer** before re-running compile.

### 6.4 Live Forge UI (`ForgeExecutionSheet.kt`)
Modal/expandable bottom sheet (or full-height sheet on compact phones) opened from `TheForgeScreen`:
- **5-Step Stage Stepper:** `Architect -> Builder -> Audit -> Compile -> Fix` with active pulse, completion checkmarks, failure/pause icons, and live elapsed timer + progress percentage during compilation.
- **Role Backend Selector Row:** Compact pills for `Architect`, `Builder`, `Auditor`, `Patcher` allowing quick switch between `Local GGUF`, `LAN Node`, and `BYOK Cloud` (respecting Air-Gap lock icons).
- **Auto-Fix Loop Controls:**
  - Switch: **"Run Compile Errors Through Loop"** (bound to `enableAutoFixLoop`, default `true`)
  - Retry-cap chips: `0`, `1`, `2`, `3`, `4`, `5` (default `3`)
  - Build Target picker: `On-Device APK` (ARM64), `BYO Cloud Sandbox`, `Termux`, `GitHub Actions`, `Paste Log`
  - Signing toggle: `Debug (Auto)` vs `Release (.jks/.p12)`
- **Streaming Agent Console:** Monospace (`jetbrains_mono.ttf`) scrollable log with auto-scroll toggle, Copy Log, and Save Log actions.
- **Telemetry Strip:** Total prompt/completion tokens, estimated USD cost, elapsed time, and `Retry X/Y`.
- **Diagnostics Panel:** Filterable (`ERROR` / `WARNING`), selectable `CompilerDiagnostic` cards showing `file:line`, severity badge, message, and **"Send Selected Errors to Patcher Agent"** button.
- **Swipe-to-Accept Unified Diff Viewer (`UnifiedDiffCard`):** Syntax-colored `+` (green) / `-` (red) / `@@` (cyan) hunks inside `SwipeToDismissBox` (swipe right = Accept & Apply, swipe left = Reject), plus explicit **Accept** / **Reject** accessible icon buttons for accessibility/TalkBack and one-handed precision.
- **Completion Actions:** One-tap **Install APK**, **Export Gradle `.zip`**, **Share APK**, and **Push to GitHub** (if configured).

### 6.5 Optional End-User BYO Remote Cloud Sandbox (`com.chumpautomation.forgepal.theforge.sandbox.*`)
Completely decoupled from any personal server:
- **`ByoSandboxStore.kt`:**
  - Stores `serverUrl`, `apiToken`, and optional `displayName` encrypted with `AndroidKeystoreCipher` (reusing `com.example.core.security.AndroidKeystoreCipher`, with a Robolectric fallback matching `ForgeIsolatedStore`).
  - **Defaults strictly to empty (`serverUrl = ""`, `apiToken = ""`, `isConfigured = false`).**
  - Rejects plain `http://` except loopback (`127.0.0.1`, `localhost`) and RFC1918 LAN addresses unless the user explicitly enables an "Allow HTTP on LAN" checkbox (**builder call**).
- **`ByoSandboxSetupDialog.kt`:**
  - Simple 3-input form: `Server URL`, `API Token` (masked with eye toggle), and optional **Paste Pairing JSON** (`{"serverUrl":"...","apiToken":"..."}` — auto-populates both fields).
  - **Test Connection** button calls `GET <serverUrl>/health` with `Authorization: Bearer <token>` and displays SDK version / readiness status.
  - Clear link: **"How to host your own sandbox"** opening `ForgeFaqScreen` directly to Section 6 (Self-Hosted Remote Cloud Sandbox).
  - **Clear / Disconnect** button wipes stored URL + token immediately.
- **`ByoSandboxClient.kt`:**
  - Guarded by `AirGapBoundaryInterceptor` (requires `gate.isHybridActive` or explicit LAN host).
  - Generic contract compatible with any self-hosted server matching the documented REST/SSE protocol (documented in FAQ Section 6):
    - `GET /health` -> readiness JSON
    - `POST /api/v1/projects/{id}/sync` -> delta sync of UTF-8 text and Base64 binary assets (SHA-256 skip unchanged)
    - `POST /api/v1/projects/{id}/builds` -> start `DEBUG` or `RELEASE` build returning `buildId`
    - `GET /api/v1/builds/{buildId}/events` -> SSE stream with `progressPercent`, `completedTasks`, `totalTasks`, log lines, and replay deduplication on reconnect (15s keepalive friendly)
    - `GET /api/v1/builds/{buildId}/artifact` -> streamed download (no buffered size cap, supports HTTP `Range` resume) written to `filesDir/theforge_outputs/<workspaceId>/<buildId>.apk` (or `.aab`).
  - **Zero hardcoded URLs, tokens, or project IDs** anywhere in source, tests, or FAQ examples (use neutral placeholders like `https://your-sandbox.example.com`).

---

## 7. Part 2 — Bundled On-Device APK Compiler (`com.chumpautomation.forgepal.theforge.compiler.*`)

### 7.1 Manifest & Play-Store-Compliant Packaging
Changes to `app/src/main/AndroidManifest.xml`:
- Add `<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />`.
- Add `android:extractNativeLibs="true"`, `android:largeHeap="true"`, and `android:networkSecurityConfig="@xml/network_security_config"` on `<application>` (builder notes: `extractNativeLibs="true"` ensures `applicationInfo.nativeLibraryDir` always contains extracted executable `.so` files for `ProcessBuilder` across Android 10–16+, paired with `packaging.jniLibs.useLegacyPackaging = true` in `app/build.gradle.kts`; `network_security_config.xml` permits cleartext at the OS socket layer solely so RFC1918 LAN HTTP endpoints work on Android 9–16+, while app-layer validators/interceptors enforce HTTPS-only for all non-LAN/non-loopback hosts).
- Register isolated compiler service:
  ```xml
  <service
      android:name="com.chumpautomation.forgepal.theforge.compiler.ApkCompilerService"
      android:process=":compiler"
      android:exported="false" />
  ```
- Register `FileProvider`:
  ```xml
  <provider
      android:name="androidx.core.content.FileProvider"
      android:authorities="${applicationId}.fileprovider"
      android:exported="false"
      android:grantUriPermissions="true">
      <meta-data
          android:name="android.support.FILE_PROVIDER_PATHS"
          android:resource="@xml/file_provider_paths" />
  </provider>
  ```
  `app/src/main/res/xml/file_provider_paths.xml` exposes only:
  - `<files-path name="built_apks" path="theforge_outputs/" />`
  - `<cache-path name="shared_exports" path="theforge_exports/" />`
  (Never expose root `filesDir` or `toolchain/`.)

### 7.2 Native Binaries in `jniLibs/arm64-v8a/`
- Package ARM64 Bionic builds of:
  - `libaapt2.so` (Termux `aapt2` `16.0.0.4-4` ARM64 ELF binary renamed to `libaapt2.so`)
  - `libzipalign.so` (ARM64 Bionic `zipalign` binary renamed to `libzipalign.so`)
  - Required shared library dependencies (`libc++_shared.so`, `libprotobuf*.so`, `libabsl_*.so`, `libfmt.so`, `libexpat.so`, `libpng*.so`, `libzopfli*.so`, etc., patched with `patchelf` to unversioned `lib*.so` SONAMEs/DT_NEEDED where Android's linker requires it — `libz.so` uses system `/system/lib64/libz.so`).
- **Execution rule:** `ProcessBuilder` resolves binaries strictly via `File(context.applicationInfo.nativeLibraryDir, "libaapt2.so")` and `"libzipalign.so"`, sets `LD_LIBRARY_PATH = context.applicationInfo.nativeLibraryDir`, and never invokes `chmod` or `setExecutable`.
- **Availability check (`CompilerToolchainManager.isNativeCompilerAvailable()`):** Returns `true` only when `Build.SUPPORTED_ABIS.contains("arm64-v8a")` AND both `libaapt2.so` and `libzipalign.so` exist in `nativeLibraryDir`.
- **Repo packaging script:** Add `scripts/fetch-arm64-native-tools.sh` to reproducibly download, verify SHA-256, `patchelf` SONAMEs, and stage the `.so` files into `app/src/main/jniLibs/arm64-v8a/`.
  - *Builder note:* Until the `.so` binaries are staged and committed (or generated at CI/build time), `app/src/main/jniLibs/arm64-v8a/README.md` documents the exact SHA-256 manifest, and unit tests verify the native-unavailable graceful fallback path as well as mocked `ProcessRunner` pipeline stages. Notice `app/build.gradle.kts` `abiFilters` includes `armeabi-v7a`, `x86`, `x86_64`, so placing `.so` files under `jniLibs/arm64-v8a/` does not break multi-ABI builds.

### 7.3 On-Demand Toolchain Bundle & SHA-256 Verification (`CompilerToolchainManager.kt`, `ToolchainDownloadWorker.kt`)
Because JVM bytecode JARs cannot execute directly on Android ART without DEXing, and `jdk.compiler` (`javax.tools`) is absent on ART:
- **In-APK dependencies (compile-time Gradle deps in `app/build.gradle.kts`):**
  - `com.android.tools.build:apksig:8.7.3` (runs directly in-process inside `:compiler` for APK v1/v2/v3 signing without needing a separate downloaded JAR).
  - `com.android.tools:r8:8.7.18` (shaded `com.android.tools.r8.D8` — runs directly in-process inside `:compiler` both for one-time toolchain DEX bootstrapping and for Stage 3 app DEXing, removing any external DEX host dependency; add any required `META-INF/*` excludes under `packaging.resources`).
- **Builder call — Official Upstream Downloads + One-Time On-Device `D8` Bootstrap:**
  Manifest JSON (`toolchain_manifest.json`, bundled in `app/src/main/assets/` with pinned official upstream URLs, exact SHA-256 hashes, sizes, and licenses). Online setup downloads **100% official upstream artifacts** from Google (`dl.google.com`) and Maven Central (`repo.maven.apache.org`, with `cache-redirector.jetbrains.com/maven-central` fallback):
  1. Official Google Android SDK platform `.zip` (API 35/36) -> verify SHA-256 and stream-extract `android.jar` (used as `-I` to `aapt2 link` and `-cp` to `kotlinc`/`ecj`, never DEXed).
  2. `kotlin-stdlib` + `annotations` (Maven Central) — compile-time stub + DEX input for generated apps.
  3. Official AndroidX Compose runtime/UI/Foundation/Material3 `.aar`/`.jar` artifacts (`dl.google.com/dl/android/maven2/...`) -> extract `classes.jar` entries into `compose-runtime-stub.jar` so Compose apps compile standalone offline.
  4. `kotlin-compiler-embeddable` (Maven Central).
  5. `kotlin-compose-compiler-plugin-embeddable` (Maven Central).
  6. `org.eclipse.jdt:ecj:3.38.0` (Maven Central — ART-compatible Java compiler for `R.java` and any `.java` sources).
  - Immediately after SHA-256 verification of the upstream JARs, `:compiler` (`largeHeap="true"`) runs in-APK `com.android.tools.r8.D8.run(...)` **once** during toolchain setup to generate `dex/kotlinc-dex.jar`, `dex/compose-compiler-dex.jar`, and `dex/ecj-dex.jar` under `filesDir/toolchain/<TOOLCHAIN_VERSION>/dex/`.
  - Every final `.jar`/`.dex` file is marked read-only (`file.setReadOnly()`, `0444`) immediately after move/bootstrap to satisfy Android 14–16+ dynamic code loading (DCL) restrictions before any `DexClassLoader` loads it.
  - **Builder note on `core-lambda-stubs` / desugaring:** Include `core-lambda-stubs.jar` (or D8 `minApiLevel >= 26` + desugaring library JAR when present) in the toolchain manifest so lambdas/default interface methods compile and DEX cleanly.
- **`ToolchainDownloadWorker.kt` (`WorkManager` `CoroutineWorker`):**
  - Supports HTTP `Range` resumable downloads to `.part` files inside `filesDir/toolchain/<version>/tmp/`.
  - Checks available disk space (`>= 2× bundle size`, minimum `500 MB` free) and reports RAM availability before starting.
  - Verifies SHA-256 of every downloaded upstream artifact before extraction/atomic rename into its final path.
  - Respects `AirGapBoundaryInterceptor` / explicit user download confirmation (clearly displays download URLs and sizes in Toolchain Setup).
  - **Offline `.zip` Toolchain Bundle Import:** Users can pick a local `.zip` bundle via Storage Access Framework (`OpenDocument`), verified against the exact same SHA-256 manifest, extracted atomically, and marked read-only — enabling true air-gapped setup and letting low-RAM devices skip on-device `D8` bootstrap.
- **Reproducible bundle builder script:** `scripts/build-ondevice-toolchain-bundle.sh` downloads the pinned upstream Maven/Google artifacts (`ecj-3.38.0`, matching `kotlin-compiler-embeddable` + `kotlin-compose-compiler-plugin-embeddable`, `android.jar`, Compose stubs), pre-runs `D8` on desktop for the offline `.zip` bundle, and prints the exact `toolchain_manifest.json` SHA-256 entries.

### 7.4 Isolated Compiler Service (`ApkCompilerService.kt` + `OnDeviceApkPipeline.kt`)
- **IPC Protocol (`Messenger` + `Bundle`):**
  - Main process (`ApkCompilerClient.kt`) binds to `ApkCompilerService` with `BIND_AUTO_CREATE`.
  - Messages (`Main -> :compiler`):
    - `MSG_START_BUILD` (`workspaceId`, `treeDirPath`, `outputDirPath`, `toolchainDirPath`, `keystoreConfigJson`, `signingMode`, `buildId`, `minSdk`, `targetSdk`)
    - `MSG_CANCEL_BUILD` (`buildId`)
    - `MSG_CLEANUP`
  - Messages (`:compiler -> Main`):
    - `MSG_STAGE_PROGRESS` (`buildId`, `stageIndex` 1..5, `stageName`, `progressPercent`, `message`)
    - `MSG_LOG_LINE` (`buildId`, `line`, `isError`)
    - `MSG_BUILD_RESULT` (`buildId`, `success`, `apkPath`, `exitCode`, `durationMs`, `fullLogPath`, `diagnosticsJson`, `errorSummary`)
  - Serializes builds inside `:compiler` (one active build at a time; rejects concurrent `MSG_START_BUILD` with busy status).
  - Handles `:compiler` process crash / OOM gracefully via `onServiceDisconnected` -> emits a structured OOM/process-terminated `MSG_BUILD_RESULT` back to `ForgeOrchestrator` with advice to close background apps or escalate to BYO Cloud Sandbox.
- **5-Stage Build Pipeline (`OnDeviceApkPipeline.kt`):**
  Working scratch directory per build: `filesDir/theforge_compiler_tmp/<buildId>/` (deleted in `finally`).
  1. **Stage 1 — Resources (`aapt2 compile` + `aapt2 link`, 0–25%):**
     - `libaapt2.so compile --dir <tree>/app/src/main/res -o <tmp>/compiled_res.zip`
     - `libaapt2.so link -I <toolchain>/android.jar --manifest <tree>/app/src/main/AndroidManifest.xml --java <tmp>/gen --min-sdk-version <minSdk> --target-sdk-version <targetSdk> --auto-add-overlay -o <tmp>/base.apk <tmp>/compiled_res.zip`
     - Streams `stderr` lines to `MSG_LOG_LINE` and stops immediately on non-zero exit.
  2. **Stage 2 — Compile Kotlin & Java (`kotlinc` + Compose plugin + `ecj`, 25–60%):**
     - Loads read-only `dex/kotlinc-dex.jar` + `dex/compose-compiler-dex.jar` in an isolated `DexClassLoader` (with `optimizedDirectory = null`, deprecated/ignored on API 26+).
     - Invokes `org.jetbrains.kotlin.cli.jvm.K2JVMCompiler` (`exec(PrintStream, args)`) with `-cp android.jar:kotlin-stdlib.jar:compose-runtime-stub.jar`, `-Xplugin=<compose-compiler-plugin>`, `-d <tmp>/classes`, passing all `.kt` files + `<tmp>/gen` (`R.java`).
     - Loads read-only `dex/ecj-dex.jar` in an isolated `DexClassLoader` and compiles `<tmp>/gen/**/*.java` + any user `.java` files via `org.eclipse.jdt.internal.compiler.batch.Main` to `<tmp>/classes`.
     - Captures all compiler errors via custom `ByteArrayOutputStream` -> `PrintStream`, flushing line-by-line over `MSG_LOG_LINE`.
  3. **Stage 3 — DEXing (`d8`, 60–80%):**
     - Invokes in-process `com.android.tools.r8.D8.run(D8Command)` directly from the in-APK `r8` Gradle dependency (no separate `dex/d8-dex.jar` classloader, reducing overhead and peak RAM).
     - Calls `D8Command.builder()` with `setMinApiLevel(minSdk)`, `setOutput(dexOutDir, OutputMode.DexIndexed)` (automatically produces multi-dex `classes.dex`, `classes2.dex`, ... when exceeding 64K method refs), program inputs (`<tmp>/classes`, `kotlin-stdlib.jar`, `compose-runtime-stub.jar`, and project `app/libs/*.jar`), and library input (`android.jar`).
     - Attaches custom `DiagnosticsHandler` to stream `d8` errors/warnings into `MSG_LOG_LINE` for `CompilerDiagnosticParser`.
     - Note: pass `--desugaring` / `desugarLibrary` config via `D8Command.Builder` when desugaring JAR is present in the toolchain manifest.
  4. **Stage 4 — Package & Align (`ApkZipPackager.kt` + `libzipalign.so`, 80–92%):**
     - **Builder call — Android 11–16+ Uncompressed `resources.arsc`:** `ApkZipPackager.kt` copies entries from `aapt2 link`'s `<tmp>/base.apk` into `<tmp>/unaligned.apk`, MUST preserve `ZipEntry.STORED` (`method = STORED`, `size`, `compressedSize`, `crc`) for `resources.arsc` and any other `STORED` entries from `base.apk` when merging `classes*.dex` and optional `assets/` files via `ZipFile`/`ZipOutputStream`. This prevents `INSTALL_PARSE_FAILED_RESOURCES_ARSC_COMPRESSED` on Android 11–16+.
     - Executes `libzipalign.so -p -f 4 <tmp>/unaligned.apk <tmp>/aligned.apk` from `nativeLibraryDir`.
  5. **Stage 5 — Sign (`ApkSigner`, 92–100%):**
     - **Debug mode (default) — Builder call (Pure-Kotlin X.509v3 Self-Signed Debug PKCS12 Generator):** `DebugKeystoreGenerator.kt` generates once (and persists in `filesDir/theforge_keys/debug.p12`, password `"android"`, alias `"androiddebugkey"`) a self-signed RSA-2048 X.509v3 certificate valid for 10,000 days using `KeyPairGenerator.getInstance("RSA")`, minimal ASN.1 DER X.509v3 TBS certificate encoding signed with `Signature.getInstance("SHA256withRSA")`, parsed via `CertificateFactory.getInstance("X.509")`, and stored via `KeyStore.getInstance("PKCS12")` (avoids unavailable `sun.security.x509` classes on ART, avoids external `keytool`, and avoids BouncyCastle APK bloat).
     - **Release mode (user keystore):** User picks `.jks` / `.p12` / `.keystore` via SAF (`OpenDocument`), copied into `filesDir/theforge_keys/user_release.keystore`, with `storePassword`, `keyAlias`, and `keyPassword` encrypted via `AndroidKeystoreCipher` (never logged or saved in plaintext).
     - Signs `<tmp>/aligned.apk` -> `<outputDir>/<buildId>.apk` in-process using `com.android.apksig.ApkSigner.Builder` with v1, v2, and v3 signing schemes enabled.
     - Runs `ApkVerifier.Builder(outputApk).build().verify()` immediately after signing to confirm integrity before reporting success.
- **Post-Build Memory Cleanup (`finally` block):**
  - Null out all `DexClassLoader` references, close all streams/zip handles, delete `<tmp>`, clear compiler static caches if present, and call `System.gc()`.
  - Optional: when `ForgeOrchestrator` finishes a build cycle and no retry is imminent, unbind and schedule idle self-stop of `:compiler` after 30s so RAM returns immediately to `LocalLlamaEngine` (**builder call**).

### 7.5 One-Tap Install & Fallback `.zip` Export
- **`ApkInstallHelper.kt`:**
  - Checks `context.packageManager.canRequestPackageInstalls()`. If `false`, launches `Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))` with a clear prompt explaining why.
  - Builds content URI via `FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)`.
  - Fires `Intent(Intent.ACTION_VIEW)` with MIME `application/vnd.android.package-archive`, `FLAG_GRANT_READ_URI_PERMISSION`, and `FLAG_ACTIVITY_NEW_TASK`.
  - Validates APK exists and verifies readable size before firing intent.
- **`ForgeZipExporter.kt`:**
  - Zips `<workspace>/tree/` into `cacheDir/theforge_exports/<projectName>-<timestamp>.zip` using normalized forward-slash paths (preventing zip-slip on re-import), ensuring standard Android Studio Gradle structure (`settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`, `app/src/main/...`), excluding transient build/tmp dirs.
  - Shares via `FileProvider` `Intent.ACTION_SEND` (`application/zip`) or saves via SAF `CreateDocument`.
  - Preserves existing `ForgeWorkspaceStorage` layout so Termux `RUN_COMMAND` staging (`ForgeVerifyRunner`) and `GitHubPushClient` continue working without changes.

---

## 8. Part 3 — In-App Build-to-Deploy FAQ (`ForgeFaqScreen.kt` + `assets/faq_build_deploy.md`)

- **Content File:** `app/src/main/assets/faq_build_deploy.md` structured with explicit section markers (`##` categories, `###` questions) covering:
  1. **Toolchain & Pre-Build Setup:** Verifying `jniLibs/arm64-v8a/` packaging (`libaapt2.so`, `libzipalign.so`), downloading or offline-importing SDK/Kotlin/Compose/ECJ/D8 toolchain JARs with SHA-256 verification, and checking free RAM (4+ GB recommended) and storage (500+ MB free) before starting a multi-agent build.
  2. **Running The Forge & Error Loop:** Assigning `Local GGUF`, `LAN OpenAI-compatible`, or `BYOK Cloud` per role (`Architect`, `Builder`, `Auditor`, `Patcher`), toggling **Run Compile Errors Through Loop** on/off, configuring retry limits (`0..5`), reviewing swipe-to-accept unified diffs, manually sending selected errors to Patcher, and resuming from a Room checkpoint after interruption or OOM.
  3. **Compiling & Signing (Debug vs. Release):** Running the `:compiler` 5-stage build, reading structured `CompilerDiagnostic` logs (and why logs persist when you leave the screen), switching from the auto-generated debug PKCS12 keystore to a persistent `.jks`/`.p12` release keystore (and backing it up safely), and verifying `zipalign -p -f 4` + APK signature scheme v1/v2/v3 via `ApkVerifier`.
  4. **Local Sideload & Install Testing:** Granting `REQUEST_INSTALL_PACKAGES` ("Install unknown apps") and `FileProvider` permissions, installing built APKs on-device, and diagnosing `INSTALL_PARSE_FAILED_MANIFEST_MALFORMED`, `INSTALL_FAILED_UPDATE_INCOMPATIBLE` (signature mismatch), `INSTALL_FAILED_NO_MATCHING_ABIS`, and `INSTALL_FAILED_INSUFFICIENT_STORAGE`.
  5. **Google Play & External Distribution:** Knowing when to export the `.zip` Gradle scaffold (projects using `ksp`, Room, Hilt, NDK, or requiring `.aab` / Play App Signing), opening the `.zip` in Android Studio, configuring internal/closed testing tracks in Play Console, keeping Termux/GitHub Actions workflows working, and keeping `app-release` upload keys distinct from debug keys.
  6. **Optional Self-Hosted Remote Cloud Sandbox (BYO):** Deploying your own Gradle build server (Docker / Cloud Run / VPS template requirements, expected REST + SSE endpoints `/health`, `/sync`, `/builds`, `/events`, `/artifact`, bearer token auth), generating a Pairing JSON, connecting via **Server URL + API Token** in ForgePal, and troubleshooting timeouts or oversized artifacts. *(Uses strictly generic placeholder URLs like `https://your-sandbox.example.com` — zero personal hostnames or project IDs.)*
- **UI (`ForgeFaqScreen.kt`):**
  - Parses `faq_build_deploy.md` into typed `FaqSection` / `FaqEntry` models (unit-testable parser `ForgeFaqParser.kt`).
  - Sticky search bar (instant case-insensitive filtering across titles, body text, and tags), category filter chips, expandable accordion cards with monospace command blocks + Copy button, and deep-link parameter (`initialSection: String?`) so buttons like **"How to host your own sandbox"** or **"Troubleshooting"** jump directly to the relevant section.
  - Linked from `TheForgeScreen` top bar (`?` icon) and `SettingsHubScreen` (**"Build-to-Deploy FAQ"** card).

---

## 9. Multi-Point Self-Audit Checklist & Verification Plan

Every implementation task and final PR/branch review must verify:

| # | Audit Constraint | Concrete Verification |
|---|---|---|
| 1 | **SELinux / W^X & DCL Compliance** | Static grep check confirming zero `chmod`, `setExecutable(true)`, or `Runtime.exec("chmod")` in `app/src/main/`; all native tools resolved via `applicationInfo.nativeLibraryDir`; `ToolchainDownloadWorker` and offline importer call `setReadOnly()` before any `DexClassLoader` load. |
| 2 | **Process Isolation & OOM Safety** | `AndroidManifest.xml` declares `android:process=":compiler"` + `android:largeHeap="true"` + `exported="false"`; `ForgePalApp.onCreate()` skips DB/LLM/servers in `:compiler`; `OnDeviceApkPipeline` releases classloaders, deletes tmp dir, and calls `System.gc()` in `finally`; unit test simulates `:compiler` disconnect/OOM recovery. |
| 3 | **Error Loop Controls** | Unit tests verify `enableAutoFixLoop = false` halts after 1 compile with `PAUSED_FOR_REVIEW`, `maxAutoFixRetries` bounds iterations `0..5`, and manual `sendSelectedDiagnosticsToPatcher()` sends only checked diagnostic IDs and stages `PENDING_REVIEW` diffs. |
| 4 | **Structured Error Parsing & Diffs** | Unit tests for `CompilerDiagnosticParser` (`aapt2`, `kotlinc`, `ecj`, `d8`, Gradle formats) and `UnifiedDiffEngine` (valid hunk, fuzz match, path traversal rejection, conflict -> `APPLY_FAILED`). |
| 5 | **Complete Build-to-Deploy FAQ** | Unit test verifies `faq_build_deploy.md` parses all 6 sections, has zero personal sandbox URLs/IDs, and Compose/Robolectric UI test verifies search filtering and deep-link expansion. |
| 6 | **Fallback Compatibility & Zero Leakage** | Round-trip test for `ForgeZipExporter` (valid Gradle scaffold, normalized paths, excludes temp files); existing `TheForgeTest` and `ForgeModuleRobolectricTest` remain green; repo-wide grep confirms zero occurrences of personal Cloud Run domains or GCP project IDs inside `/home/antigravity/ForgePal`. |

Additional targeted tests to include:
- Room `MIGRATION_4_5` test (upgrade from v4 schema preserves existing tables and creates `forge_runs`, `forge_stage_checkpoints`, `forge_patches` with indices/FKs).
- `ForgeRoleBackendRouter` tests: Air-Gap blocks `ByokCloud` and public IPs in `LanOpenAi`, allows loopback/RFC1918/`.local` in `LanOpenAi`, serializes `LocalGguf` concurrency to `1`, enforces `maxCostUsdPerRun`.
- `ToolchainDownloadWorker` SHA-256 mismatch rejection, read-only flag, and resumable `Range` offset handling (with mocked `MockWebServer` or fake HTTP server).
- `ByoSandboxStore` encryption round-trip, default-empty check, Pairing JSON parsing, HTTP-on-LAN guard, and `ByoSandboxClient` SSE reconnect deduplication.
- `OnDeviceApkPipeline` orchestrated stage order, signing (`DEBUG_AUTO` PKCS12 generation + `ApkSigner` + `ApkVerifier`), and cleanup on failure using fake `ProcessRunner` / JVM classpath adapters.
- `ApkInstallHelper` `canRequestPackageInstalls()` branch and `FileProvider` URI authority check under Robolectric.

---

## 10. What's Left to the Builder

The builder may decide minor implementation details without re-consulting the user:
- Exact Material 3 visual layout, spacing, chip colors, and icons inside `ForgeExecutionSheet`, `ByoSandboxSetupDialog`, and `ForgeFaqScreen` (matching existing ForgePal theme tokens in `com.example.ui.theme.ForgePalTheme`).
- Exact pre-DEXed toolchain version tag (e.g., `tc-2026.12-kt2.0-api35` or matching Kotlin version bundled in the downloadable archive — note Kotlin compiler version in the downloadable bundle does *not* have to equal ForgePal's own Kotlin `2.4.21` build plugin; pick a stable release whose `kotlin-compiler-embeddable` + `compose-compiler-plugin-embeddable` + `compose-runtime` ABI match exactly).
- Exact `android.jar` API level in the initial downloadable bundle (recommend `android-35` or `android-36`, matching upstream Google availability and `targetSdk` compatibility).
- Exact internal packaging of `UnifiedDiffEngine` (pure Kotlin Myers/context-matching patcher with zero heavy deps).
- Exact wording and layout of `faq_build_deploy.md` copy within the 6 required sections (keeping every verification step actionable and accurate).
- Exact Compose state-holder structure (`ViewModel` vs. controller inside `TheForgeModule`).

---

## 11. Summary of Builder Calls Made During Review

To complete the design without requiring an extra round of questions, the following engineering calls were folded into this specification:

1. **Official upstream toolchain downloads + one-time `:compiler` `D8` bootstrap:** Bundle both `com.android.tools.build:apksig:8.7.3` and `com.android.tools:r8:8.7.18` directly in `app/build.gradle.kts`, fetch 100% official upstream Google/Maven Central artifacts with pinned SHA-256 hashes, run in-APK `D8.run(...)` once inside `:compiler` during toolchain setup to produce `dex/kotlinc-dex.jar`, `dex/compose-compiler-dex.jar`, and `dex/ecj-dex.jar`, and mark every loaded `.jar`/`.dex` read-only (`0444`). Offline pre-DEXed `.zip` import remains supported for air-gapped or low-RAM devices.
2. **LAN HTTP `network_security_config.xml` + app-layer HTTPS guard:** Permit cleartext at the OS socket layer via `app/src/main/res/xml/network_security_config.xml` (because Android `<domain-config>` XML lacks IP/CIDR wildcards for RFC1918 LAN addresses like `192.168.x.y`), while strictly enforcing HTTPS-only for all non-loopback / non-RFC1918 / non-`.local` URLs across `ApiCredentialStore`, `ForgeRoleBackendRouter`, `ForgeCloudClient`, and `ByoSandboxStore` (plus `.followRedirects(false)` and DNS validation in `LanHostValidator`).
3. **100% offline `LOCAL_ONLY` mode unlock:** Enabling The Forge with `ForgeProvider.LOCAL_ONLY` unlocks `TheForgeScreen` and `ForgeExecutionSheet` for offline `LocalGguf`, `LanOpenAi`, `ON_DEVICE_COMPILER`, `.zip` export, and sideload install without requiring any cloud API key; `ByokCloud`, `GitHubPushClient` (requiring `gate.activeProvider != ForgeProvider.LOCAL_ONLY`), and non-LAN `BYO_REMOTE_SANDBOX` stay gated behind Hybrid cloud opt-in.
4. **Uncompressed `STORED` `resources.arsc` preservation:** `ApkZipPackager.kt` explicitly preserves `ZipEntry.STORED` (`method`, `size`, `compressedSize`, `crc`) for `resources.arsc` and any other `STORED` entries from `aapt2 link`'s `base.apk` before running `libzipalign.so -p -f 4`, preventing `INSTALL_PARSE_FAILED_RESOURCES_ARSC_COMPRESSED` on Android 11–16+.
5. **Pure-Kotlin DER X.509v3 `debug.p12` generator:** `DebugKeystoreGenerator.kt` creates the auto-generated RSA-2048 self-signed debug PKCS12 keystore using standard `KeyPairGenerator` + minimal ASN.1 DER TBS encoding + `SHA256withRSA` + `CertificateFactory` + `KeyStore.getInstance("PKCS12")`, avoiding unavailable `sun.security.x509` classes and BouncyCastle APK bloat.
6. **64 KB SQLite checkpoint log cap + disk `build_errors.log`:** Keep structured diagnostics and concise stdout/stderr tails (≤ 64 KB) inside Room `forge_stage_checkpoints` while persisting the full raw log in `filesDir/theforge_workspaces/<id>/build_errors.log` to avoid CursorWindow limits.
7. **30s idle `:compiler` unbind/self-stop:** After a build cycle completes with no retry imminent, unbind and schedule idle self-stop of `:compiler` after 30 seconds so RAM returns immediately to `LocalLlamaEngine`.
8. **Backward-compatible UI parameter defaults:** All new parameters on `TheForgeScreen` and `SettingsHubScreen` carry default values so existing Robolectric/Compose tests compile and pass unchanged, and `MainActivity` adds `isForgeFaqRoute` to `isSubRoute`.
