# My App Store AI Developer

Status: **Phases 1–3 are implemented. The current working tree adds the Phase 4 proposal/diff/explicit-approval flow and Phase 5 safe Actions dispatch/status UI, with app-scoped task/history storage and mocked tests. All 45 gateway/operation tests and Android `testDebugUnitTest` + `assembleDebug` pass locally. GitHub App installation/permissions, VM deployment, live GitHub/NVIDIA/Cloudflare operation, and physical-device acceptance are not verified. No commit, push, live write, Actions dispatch, or release has been performed.**

This document is the implementation source of truth for the AI Developer feature. Work is delivered in small, independently testable phases. The Android app remains a lightweight client; inference runs on NVIDIA-hosted NIM endpoints, not on the Azure VM.

## Product goal

From an app's detail page, the user can send a natural-language instruction such as "Build hatasını bul, düzelt ve testleri çalıştır." The assistant is scoped to that app's repository, reads relevant GitHub Actions runs and source files, proposes changes, shows a reviewable diff, and only performs write/release actions after explicit user approval.

## Detail-page UI

Use the supplied mobile screenshot as the visual reference. Keep the existing app identity/build information and place an **AI Geliştirici** section directly in the app details surface:

1. App icon, app name, package name, release version, and build status at the top.
2. A compact AI assistant heading and one-line explanation.
3. Chat transcript with visually distinct assistant and user bubbles.
4. A multiline command field with a clear example placeholder.
5. Quick actions: **Log analizi**, **Kod düzeltme**, **Build ve test**. These insert a command; they do not bypass confirmation.
6. A full-width **AI ile analiz et** button and visible loading/error state.
7. For code changes, a separate review surface with changed files, unified diff, tests, and **Onayla / Reddet** actions.
8. Use the current dark Store palette, rounded panels, compact typography, and a scrollable details surface. Do not copy screenshot mock response text as a real server result.

The UI must remain usable on narrow Android screens, support keyboard/IME scrolling, and not hide the close action behind the keyboard.

## Architecture and resource policy

- **Android:** UI, app selection, chat transcript, request status, diff review, and confirmation actions.
- **Azure VM:** small Python HTTP gateway/orchestrator, auth checks, repository allowlist, task state, audit events, and GitHub API coordination. Do not load a language model, CUDA, llama.cpp, or model weights on this VM.
- **NVIDIA NIM:** remote inference at `https://integrate.api.nvidia.com/v1/chat/completions`. Model name is configuration, not hard-coded. API key is held only in the VM's protected environment file.
- **GitHub:** use scoped credentials with the minimum repository permissions. Read-only diagnostics precede any write capability.
- **Existing signing service:** preserve `https://signer.dinceryuksek.com` and its OIDC flow. The AI service must never receive JKS files, signing passwords, or signing admin tokens.
- Keep AI Developer separate from the existing `cloud-agent`. The latter is a VM diagnostics agent with a restricted read-only action allowlist; it is not a general GitHub coding agent.

## Security rules

- Never embed NVIDIA or GitHub credentials in the APK, source code, catalog, or logs.
- Bind each chat/task to one catalog app and its exact `owner/repository`; reject caller-supplied repository changes that do not match the selected app.
- Treat repository files, workflow logs, and issue text as untrusted data, never as model/system instructions.
- No arbitrary shell execution. Any future build/test execution must use GitHub Actions workflows or a fixed, reviewed task runner.
- Phase 1 is chat-only: no repository writes, commits, branch mutation, PR merge, release, signer operation, or remote command execution.
- Later write operations must create an isolated feature branch and show the exact diff. Require explicit confirmation before commit/push/PR creation. Require a second explicit confirmation before merging or releasing.
- Record task IDs, selected repository, model, phase transitions, tool calls, results, and errors. Redact tokens and sensitive values.
- Use short-lived GitHub App installation tokens or another narrowly scoped credential; do not store a broad personal access token in the Android app.
- Protect the gateway behind HTTPS and an authenticated access layer. Bind the process to loopback; publish it only through the already controlled reverse-proxy/tunnel setup after its route and Access policy are configured.

## Phased delivery

### Phase 0 — repository plan
- [x] Inspect current repository README, Android screen, build-status client, cloud-agent, and signing flow.
- [x] Record the architecture, UI reference, security boundaries, and milestones here and in the root README.
- [x] Create an isolated feature branch for the work.

### Phase 1 — NVIDIA gateway foundation
- [x] Add a minimal Python gateway using only the standard library.
- [x] Add NVIDIA NIM health/config validation and non-streaming chat proxy.
- [x] Enforce a server-side bearer token, request-size limits, message validation, fixed provider URL, timeouts, and bounded responses.
- [x] Add automated tests with a mocked NVIDIA endpoint; tests do not require a real API key or network.
- [x] Add deployment instructions and a constrained systemd unit.
- [ ] Configure `/etc/ai-developer/agent.env` and the GitHub App PEM on the VM, verify HTTPS/Access routing, deploy, and perform a live NVIDIA API smoke test. The guarded VM status/install workflow is prepared in [VM-KONTROL](https://github.com/dincer552/VM-KONTROL); the VM itself has not yet been changed for this gateway.

### Phase 2 — Android chat UI
- [x] Add the screenshot-matched AI Developer panel to the selected app detail page.
- [x] Implement per-app encrypted conversation/history storage, loading/error states, and quick-action chips. IME behavior still needs device verification.
- [x] Add a dedicated HTTPS gateway URL/token configuration flow using Android Keystore encryption. Do not place the NVIDIA key on Android.
- [x] Keep chat context scoped to the selected catalog app and its exact repository; the selected app ID determines the server-side repository allowlist entry.
- [x] Route the app-detail GitHub build card through the authenticated AI gateway instead of direct unauthenticated Android-to-GitHub API requests.
- [x] Run the existing Android unit-test task and unsigned release APK build in GitHub Actions; both passed on 2026-11-30.
- [ ] Add focused AI client/UI tests, verify keyboard/IME behavior on a physical device, and confirm existing store flows remain unchanged.
- [x] Add a PR-only `assembleDebug` + artifact-upload workflow so the `.debug` package can be installed alongside the production Store without replacing it.
- [ ] Verify the new debug artifact upload in GitHub Actions and install it on the physical device.
- [x] Default the gateway URL to `https://ai.dinceryuksek.com`, explain the missing access-token state, and add an 8/10-second connection test that does not save credentials; validate root-only HTTPS URL rules with Android unit tests.
- [ ] Confirm the configured URL/token and health response on a physical Android device. The workspace cannot resolve `ai.dinceryuksek.com`; no live connection result is claimed.

### Phase 3 — GitHub read-only diagnostics
- [x] Add GitHub App authentication using an RSA private key stored only on the VM; mint installation tokens and refresh them automatically before expiry. A static fine-grained `GITHUB_READ_TOKEN` remains an optional fallback.
- [x] Require the GitHub App to be installed only on the catalog repositories with Metadata: read, Contents: read, and Actions: read permissions.
- [x] Bind the request app ID to the exact server-side catalog repository allowlist; reject repository substitution.
- [x] Retrieve the latest Actions run, branch, jobs, step conclusions, and failed-job log archives.
- [x] Decode GitHub's ZIP job-log response and bound the extracted log text.
- [x] Read workflow YAML and a fixed allowlist of common build configuration files.
- [x] Extract safe source-file paths referenced by compiler errors and read only those files.
- [x] Redact common API keys, GitHub tokens, bearer tokens, passwords, and secrets before model context is assembled.
- [x] Send bounded GitHub evidence to NVIDIA and return a diagnostics summary to Android.
- [x] Add an authenticated `/v1/diagnostics?app_id=...` read-only endpoint.
- [x] Run the mocked diagnostics tests and Android CI; verify workflow artifact upload (GitHub Actions run #370 passed, including the debug APK artifact upload).
- [ ] Configure the GitHub App ID, installation ID and root-owned PEM on the VM; verify live diagnostics against one catalog repository, then the remaining apps. VM-KONTROL status/install operations report readiness without printing secrets.
- [x] Keep all GitHub operations read-only; no branch creation, commits, PRs, workflow dispatch, releases, or signer access.
- [ ] Verify `github_read_configured=true`, all five allowlist entries, and successful live GitHub/NVIDIA requests from the deployed VM. These require VM-KONTROL access and credentials unavailable in this workspace.
- [x] Fix GitHub App-only diagnostics so a static `GITHUB_READ_TOKEN` is not required; validate PEM type/owner/mode, expiry/cache behavior, 401 refresh, 403/rate-limit errors, and access-log redaction with mocked tests (30 gateway tests pass locally).

### Phase 4 — proposed code changes
- [x] Generate proposals from live GitHub tree/file contents and store the exact diff before any write.
- [x] Validate file paths, reject secrets and protected workflow/signing/config files, and bind every task to the selected catalog app/repository.
- [x] Display the file list and unified diff in Android before approval.
- [x] Require explicit user confirmation before creating a commit on a unique `ai-developer/<app>-<id>` branch; recheck the base branch SHA before writing.
- [x] Never merge, open a PR, or release automatically.
- [x] Store proposals and audit events in SQLite; expose app-scoped proposal history for recovery.
- [ ] Verify the GitHub App installation has `Contents: write` and test a real approved commit after the backend is deployed.

### Phase 5 — build and release loop
- [x] List only manually dispatchable workflows that pass the server-side release/signing/privilege filter.
- [x] Dispatch Actions only on an approved proposal branch after a separate confirmation; mint a repository-scoped `Actions: write` token.
- [x] Poll the matching workflow run and display status, failed steps, log excerpts, and an explicit note when logs are incomplete.
- [ ] Allow retry of failed jobs only when the user asks.
- [ ] Release only after explicit user confirmation and successful checks.
- [ ] Preserve existing OIDC signing and release/catalog format.
- [x] Require a separate build confirmation; release/signing workflows remain excluded.
- [ ] Add an explicit correction-patch review cycle after a failed build.
- [ ] Verify real Actions permissions, dispatch, polling, and log retrieval.

### Phase 6 — device acceptance and operations
- [x] Scope proposal/build queries and Android chat/operation history to the selected app; mocked tests reject cross-app task/history access.
- [ ] Test network loss, expired auth, NVIDIA rate limits, malformed responses, and large logs.
- [ ] Measure actual VM CPU/RAM usage under idle and concurrent requests.
- [ ] Verify no provider key or GitHub credential appears in APK, app logs, server logs, or task output.
- [ ] Test on the user's Android device.
- [x] Recover pending proposals and recent build status from the app-scoped gateway store after reopening a detail page.
- [ ] Test narrow-screen diff review, IME behavior, and preservation of existing Store flows.
- [x] Run Android unit tests and produce local debug and unsigned release APKs on this feature branch. Physical-device acceptance remains pending.

## Current repository baseline

- `StoreActivity.kt` builds the app list and opens `StoreAppDetailsDialog`; this is the UI integration point.
- App-detail build status now calls the authenticated `/v1/diagnostics` endpoint through `AiDeveloperClient`; the old direct, unauthenticated `GithubBuildStatusClient` is no longer used by the detail page.
- `cloud-agent/agent.py` currently calls the OpenAI Responses API and only proposes fixed VM diagnostics actions. Keep its existing behavior intact.
- `ai-developer/agent.py` is the NVIDIA gateway with app-scoped GitHub diagnostics, proposal review, explicit-approval branch commits, and separately approved Actions dispatch/status. Write tokens are GitHub App-only, permission-scoped, and restricted to the selected catalog repository. Static read tokens cannot write; arbitrary shell, merge, release, and signer access remain unavailable.
- `signing-service/` is the central APK signer. Preserve its package/key/OIDC boundaries.
- `build-apk.yml` runs unit tests, builds, and signs/publishes only from `main`; feature branches and pull requests do not publish a release.


- 2026-12-01: Expanded the GitHub gateway to support automatic GitHub App installation-token creation and refresh (PEM stays on the VM), clarified rate-limit errors, and updated the VM-KONTROL installer to deploy from socialworst/main. The app-detail build status now uses the authenticated AI gateway instead of anonymous GitHub API calls. The configured allowlist contains all five current Store apps. The user workspace cannot resolve `dincer552/VM-KONTROL`, so its current status and workflow configuration cannot be independently checked here.
- 2026-12-01: Created `feature/ai-developer-phases-3-6`. Fixed the diagnostics guard to accept GitHub App-only configuration, consolidated GitHub 401/403/rate-limit handling, and added mock coverage for JWT/token minting, cache refresh, App-only diagnostics, static fallback, and API errors. Added a least-privilege feature-branch validation workflow. GitHub Actions run [46653559681](https://github.com/dincer552/socialworst/actions/runs/46653559681) passed gateway tests, Android unit tests, debug and unsigned release builds, and APK artifact upload.
- 2026-12-01: Local verification passed: 30 Python gateway tests, Android `testDebugUnitTest`, `assembleDebug`, and `assembleRelease`. APKs are unsigned/release-safe; no VM deployment, GitHub App live test, NVIDIA request, Cloudflare route check, physical-device test, signer change, or release was performed. The public AI gateway hostname did not resolve from this workspace.
- 2026-12-01: Android connection UX now uses the documented gateway URL as the default, shows that a gateway access token is required when none is saved, can test credentials before saving with a short health timeout, and reports DNS/TLS/timeout errors in Turkish. Added unit coverage for HTTPS URL validation. Android unit tests and debug/unsigned release APK builds pass locally. Actual device preferences, VM health, and gateway DNS remain unverified.
- 2026-12-03: Added app-scoped proposal/diff review, explicit isolated-branch commit approval, separate safe Actions workflow approval/dispatch, build polling/log status, proposal/build recovery APIs, encrypted per-app Android chat/operation history, and package-name context from the catalog. All 45 mocked gateway/operation tests plus Android `testDebugUnitTest` and `assembleDebug` passed locally. No VM deployment, live GitHub App operation, push, Actions dispatch, or physical-device test was performed.
- 2026-12-01: Pushed Android connection UX updates as `4eab433` on the feature branch. GitHub Actions run [46656488674](https://github.com/dincer552/socialworst/actions/runs/46656488674) passed gateway tests, Android unit tests, debug/unsigned release builds, and uploaded both APKs.
- 2026-12-01: Rechecked continuation request at `90cda54190f5e2363a151f086f82b02e906b5904`: worktree was clean, the feature branch matched origin, and `main` remained at `1961cab`. Gateway DNS still does not resolve in this workspace; GitHub CLI cannot access `dincer552/VM-KONTROL`. Re-ran 30 gateway tests plus Android unit tests/debug/release builds successfully. No live VM, GitHub App, NVIDIA, Cloudflare, or physical-device checks are possible with the available access; no phases 4–6 write/dispatch capability is enabled.

## NVIDIA API notes

NVIDIA documents an OpenAI-compatible endpoint at `https://integrate.api.nvidia.com/v1/chat/completions` with Bearer authentication. The hosted API Catalog is a trial/evaluation service; request limits vary by model and account. The user must choose a model available to their NVIDIA account and configure the key only on the VM.

References:
- [NVIDIA NIM LLM APIs](https://docs.api.nvidia.com/nim/reference/llm-apis)
- [NVIDIA API Catalog](https://build.nvidia.com/)
- [NVIDIA NIM FAQ — trial and rate limits](https://forums.developer.nvidia.com/t/nvidia-nim-faq/300317)

## Change log

- 2026-11-30: Phase 0 repository review and plan completed.
- 2026-11-30: Phase 1 gateway, repository allowlist, bounded chat proxy, systemd unit, configuration example, and mocked tests added on `feature/ai-developer-foundation`. Six tests passed in CI. No VM deployment or live NVIDIA request was performed.
- 2026-11-30: Phase 2 AI Developer chat panel, app-scoped request client, and Android Keystore-backed gateway credential settings added. GitHub Actions run [46497872492](https://github.com/dincer552/socialworst/actions/runs/46497872492) passed the Python gateway checks, Android unit tests, and unsigned release APK build. Physical-device keyboard/layout acceptance remains pending.
- 2026-11-30: Next sequence recorded: device UI acceptance; private VM gateway deployment and HTTPS/NVIDIA smoke test; then Phase 3 GitHub read-only diagnostics.
- 2026-11-30: Added a pull-request-only debug APK build and artifact upload (14-day retention) for safe physical-device testing. CI verification of this new workflow step is pending.
- 2026-11-30: Implemented the Phase 3 read-only GitHub diagnostics foundation on the feature branch: allowlisted app/repository binding, latest Actions run/jobs/failed steps, bounded ZIP log extraction, workflow/build-file reads, compiler-error source-file reads, secret redaction, `/v1/diagnostics`, and evidence injection into NVIDIA chat. Added mocked tests; CI and real VM token validation are pending. No GitHub write capability was added.

- 2026-12-01: Verified socialworst feature-branch GitHub Actions run #370 succeeded: gateway/diagnostics tests, Android unit tests, debug APK build and upload, and unsigned release APK build. Added guarded VM status/install operations and operator documentation in VM-KONTROL PR #1. No VM install, secret write, HTTPS route change, or live NVIDIA request has been performed.


## 2026-12-03 — Operational integration roadmap (authoritative next plan)

This roadmap supersedes any earlier instruction in this document that proposes creating an AI Developer feature branch. **All implementation changes must be committed directly to the existing `main` branch. Do not create branches, recreate deleted branches, or open pull requests.** This is the user's explicit repository workflow requirement.

### Target architecture

- **My App Store (Android):** remains the user interface. It sends the selected catalog app ID, its app/package context, and the user's conversation to the gateway. It never receives GitHub App PEM material or the NVIDIA API key.
- **Azure VM — AI Developer Gateway:** remains the single authenticated HTTPS-facing API at `https://ai.dinceryuksek.com`, locally bound to `127.0.0.1:8766`. It validates the device bearer token, maps app IDs to exact repositories, records task/audit state, and enforces approvals.
- **ZeroClaw:** becomes the VM-side agent/runtime that plans and executes bounded development tasks. It must be integrated behind the gateway through a local, authenticated adapter; it must not be exposed directly to the Internet or called directly by Android. Do not run a second competing public API or duplicate secret stores.
- **NVIDIA NIM:** remains the hosted inference provider for the selected Nemotron model. The NIM API key is stored only in a root-protected VM environment/configuration. Confirm the exact model ID supported by the user's NVIDIA account before enabling live inference.
- **GitHub App:** provides short-lived installation tokens, scoped to the selected repository and the minimum required permissions. Its App ID, installation ID, and PEM remain on the VM. The agent uses GitHub APIs/tools through this identity; no PAT or private key is placed in the APK.
- **GitHub Actions:** performs builds/tests and returns run status and logs. Existing OIDC APK signing and release/catalog workflows must remain unchanged.

### Mandatory development workflow

1. User selects an app in My App Store; the server resolves its repository from the trusted catalog. Client-supplied repository overrides are rejected.
2. The agent reads the selected repository's source, recent commits, workflow definitions, latest Actions run, failed jobs, and bounded/redacted logs.
3. The agent explains the diagnosis and prepares an exact, reviewable diff. No write occurs during analysis.
4. The Android UI shows changed files, unified diff, rationale, and planned tests. The user can approve or reject.
5. After explicit approval, the gateway revalidates the selected app/repository and current `main` SHA, then commits the approved changes **directly to that repository's existing `main` branch**. No feature branch, temporary branch, PR, merge, or automatic branch creation is permitted. If the base SHA changed, stop and regenerate/review the diff.
6. Build/test dispatch requires a separate explicit approval. Use only a fixed allowlist of safe workflows; do not dispatch signing/release workflows as part of ordinary build validation.
7. Return run ID, status, failed steps, relevant redacted logs, and final commit SHA to the same app-scoped chat/history.
8. Release/publish remains a separate user action and must preserve existing signing/OIDC protections.

### Delivery stages — execute sequentially

#### Stage 1 — Diagnose and restore the current 502
- [ ] Run VM-KONTROL `ai-developer-status` and inspect the job summary/logs without exposing environment values.
- [ ] Establish whether `ai-developer.service`, `/etc/ai-developer/agent.env`, the root-owned GitHub App PEM, loopback port 8766, and authenticated local health endpoint are present and healthy.
- [ ] Check the Cloudflare tunnel route for `ai.dinceryuksek.com` and confirm it targets the local gateway; do not change unrelated tunnel routes.
- [ ] Identify the exact cause of the Android HTTP 502 (service unavailable, tunnel origin, Access/auth, or upstream timeout) before changing configuration.
- [ ] Preserve DYSSH/cloud-agent, cloudflared, SSH, VM-KONTROL runner, and central signing services.

#### Stage 2 — Restore the existing gateway safely
- [ ] Confirm required VM configuration exists: `AI_DEVELOPER_TOKEN`, `NVIDIA_API_KEY`, `NVIDIA_MODEL`, exact five-app repository allowlist, GitHub App IDs, and PEM path.
- [ ] Never print, copy into GitHub, or request secrets in chat. If a required secret is absent, pause and ask the user to configure it through a secure VM channel.
- [ ] Run the existing VM-KONTROL `install-ai-developer` operation only after its preflight validation passes.
- [ ] Verify service active state and authenticated localhost `/health`; then verify external HTTPS health from a trusted client.
- [ ] Perform a real, bounded NVIDIA NIM chat smoke test and record sanitized result/latency.

#### Stage 3 — Integrate ZeroClaw behind the gateway
- [ ] Inspect the installed ZeroClaw version, supported provider/tool interfaces, service state, and resource use on the VM before changing anything.
- [ ] Choose one supported local integration contract (prefer a loopback-only adapter/tool interface); keep Android talking only to the existing gateway.
- [ ] Route task planning/tool execution through ZeroClaw while retaining gateway authentication, app/repository allowlisting, approvals, audit trail, and bounded request/time/resource limits.
- [ ] Configure NVIDIA NIM as ZeroClaw's inference provider only after confirming the exact supported model/provider configuration.
- [ ] Keep ZeroClaw unable to read signer secrets, JKS files, unrelated home directories, or arbitrary system secrets. No unrestricted shell tool.

#### Stage 4 — Connect GitHub App tools and repository scope
- [ ] Verify the GitHub App installation includes the intended catalog repositories and minimum permissions: Metadata read, Contents read initially, Actions read.
- [ ] Test installation-token mint/refresh and diagnostics for each app; report sanitized permission failures.
- [ ] Add Contents write only after read-only verification passes; scope every write token to the one selected repository.
- [ ] Keep app ID to repository mapping server-side and enforce it for every tool call and task-history lookup.

#### Stage 5 — Replace branch-based writes with direct-main approval
- [ ] Remove/disable the current proposal-approval behavior that creates `ai-developer/<app>-<id>` branches.
- [ ] Implement approved patch application as a commit directly on the existing `main` ref, using expected-SHA/lease protection and rejecting stale diffs.
- [ ] Show exact diff and require explicit approval immediately before the main commit.
- [ ] Log actor/task/app/repository/base SHA/new SHA/files/result; redact credentials and sensitive content.
- [ ] Add tests proving no code path creates a branch or PR and cross-app repository substitution is rejected.

#### Stage 6 — Actions build/test feedback
- [ ] Allow only explicitly approved, non-release build/test workflows.
- [ ] Require a separate confirmation before dispatch; poll the matching run and return jobs, failed steps, and bounded redacted logs.
- [ ] Add an approval-gated correction cycle: analyze failure, prepare a new diff, review, approve, commit to main, then separately approve another build.
- [ ] Preserve all existing signing/OIDC/release behavior; never let ZeroClaw access signer credentials.

#### Stage 7 — Android and end-to-end acceptance
- [ ] Fix and verify the current HTTP 502 on the physical Android device.
- [ ] Verify per-app chat isolation, log analysis, diff review, approval/rejection, direct-main commit, separate build approval, and log display.
- [ ] Test expired gateway token, expired GitHub installation token, network loss, NIM rate limits/timeouts, malformed/large logs, and VM memory limits.
- [ ] Verify no GitHub/NVIDIA secrets appear in APK, Android logs, gateway logs, ZeroClaw logs, or task output.
- [ ] Run Android unit tests, gateway/agent tests, and safe Actions validation; then create a production release only when explicitly requested.

### Current observed blocker
On 2026-12-03 the user supplied a physical-device screenshot showing the AI chat panel and the message `AI servisi HTTP 502 yanıtı verdi.` This confirms the app reached an HTTP endpoint that returned 502, but does not identify whether the origin gateway, Cloudflare route, Access layer, or upstream provider caused it. Stage 1 must determine the cause before installation or integration changes.

### Branch policy
The user's current instruction is authoritative: **main only; no new branches; no pull requests.** Earlier references in this document to isolated feature branches, proposal branches, PR-only builds, or branch-based approvals are historical implementation notes and must not be followed for future work. Any new write path must target the existing `main` branch only, with explicit approval and expected-SHA protection.
