# My App Store for Android

My App Store is a lightweight private Android app catalog. It does not contain SSH connectivity, terminal, Cloudflare tunnel, or NES emulator functionality. Those features live in separate applications.

## Package identity and updates

- Application ID remains `com.dincer552.hattrickssh` to preserve the existing installation and update path.
- Existing production signing identity is the original JKS and alias `hattrickssh`; do not replace it.
- The Store Release contains `my-app-store.apk` and the temporary compatibility alias `ssh-client.apk`.
- Version codes increase with GitHub Actions run numbers.
- Android accepts an in-place update only when the package ID and signing certificate remain compatible.

## Catalog

The store reads [app-catalog.json](./app-catalog.json):

- **My App Store** — this app, from this repository's Releases.
- **DYSSH** — [dincer552/dyssh](https://github.com/dincer552/dyssh), asset `dyssh.apk`.
- **InstaViewer** — [dincer552/instaviewer](https://github.com/dincer552/instaviewer), asset `instaviewer.apk`.

The app checks each latest GitHub Release, downloads the configured APK asset, verifies its SHA-256 digest when available, and asks Android's package installer to install it.

## AI Developer — phased implementation

My App Store will gain an app-scoped AI developer directly inside each app's detail page. The UI follows the mobile reference: app/build summary, **AI Geliştirici** heading, assistant chat bubbles, multiline command box, **Log analizi / Kod düzeltme / Build ve test** quick actions, and a full-width **AI ile analiz et** action. Proposed source changes will be shown as a diff with explicit approval controls.

The architecture keeps inference out of the VM:

- **NVIDIA NIM** runs the model remotely through its OpenAI-compatible API.
- **Azure VM** runs only a small authenticated gateway/orchestrator, task state, audit logs, and GitHub coordination. No model weights, CUDA, or local LLM runtime are required.
- **Android** is the UI client. NVIDIA and GitHub credentials must never be embedded in the APK.
- Each AI session is bound to the exact repository associated with the selected catalog app.
- Repository/log content is untrusted input. No arbitrary shell execution is allowed.
- GitHub changes are prepared on an isolated branch and shown as a diff. Commit/PR creation requires explicit approval; merge/release requires a separate approval.
- The existing OIDC signing service remains isolated. AI must never access JKS files, signing passwords, or signing admin tokens.

The existing `cloud-agent/` remains a restricted VM diagnostics agent; it is not silently repurposed as a code-writing agent. The implementation checklist is in [AI_DEVELOPER_PLAN.md](./AI_DEVELOPER_PLAN.md). Phases 1–3 are implemented. The current local changes on `feature/ai-developer-phases-3-6` add app-scoped code proposals with a reviewable diff, explicit approval before isolated-branch commits, separately approved safe Actions dispatch, build polling/log excerpts, and app-scoped encrypted conversation/task recovery. All 45 mocked gateway/operation tests and Android `testDebugUnitTest` + `assembleDebug` pass locally; these new changes have not been pushed or run in GitHub Actions. GitHub App installation/permissions, VM deployment, live NVIDIA/GitHub/Cloudflare operation, and physical-device acceptance remain unverified. No commit, push, live write, Actions dispatch, or release has been performed.

On 2026-12-01, the VM/gateway access checks were repeated from the feature branch: `dincer552/VM-KONTROL` remained unavailable to the active GitHub account and `ai.dinceryuksek.com` did not resolve from the workspace. Gateway and Android tests/builds do not establish live service connectivity.

### AI Developer — next steps

The work is being delivered in this order; see [AI_DEVELOPER_PLAN.md](./AI_DEVELOPER_PLAN.md) for the detailed checklist.

1. **Physical-device UI acceptance:** a PR-only Debug APK artifact is now added to the workflow. It uses the `.debug` application ID suffix so it can be installed beside the production Store. After the new CI run uploads it, install that artifact and verify chat scrolling, keyboard/IME behavior, small-screen layout, connection settings, and existing Store install/update flows.
2. **Private gateway deployment:** merge and use [VM-KONTROL PR #1](https://github.com/dincer552/VM-KONTROL/pull/1). Run `ai-developer-status` first. Configure the NVIDIA model/key, GitHub App ID/installation ID/private-key file, catalog allowlist, and separate AI gateway token directly in `/etc/ai-developer/agent.env` on the VM; then run `install-ai-developer` and verify authenticated loopback health. The App must be installed only on catalog repositories with Metadata: read, Contents: read/write, and Actions: read/write. The workflow does not alter HTTPS routing; add an authenticated private HTTPS route only after the local smoke test, without opening the gateway port publicly.
3. **Live NVIDIA smoke test:** verify authenticated health and one chat request without exposing the provider key to Android or logs.
4. **GitHub read-only diagnostics:** the gateway supports GitHub App JWT and installation-token renewal, a static-token fallback, app/repository allowlisting, latest workflow/job/step lookup, bounded ZIP log extraction, workflow/build-file reads, compiler-error source-file reads, secret redaction, and automatic evidence injection into NVIDIA chat. Live VM validation and confirmation of App installation scope remain pending.
5. **Review and verify the code-change flow:** confirm the exact diff/repository/branch in the Android UI before explicit commit approval; then separately confirm workflow dispatch. Real GitHub App write permissions and Actions execution are not available in this workspace.
6. **Build/test loop:** poll the matching Actions run and display failed steps/log completeness; do not automatically retry or publish without user intent.
7. **Release:** after successful checks, require a separate explicit approval and preserve the existing OIDC signer and catalog release format.

The current CI run does not prove the physical-device UI or live NVIDIA connectivity. No Azure VM configuration, NVIDIA secret, GitHub credential, tunnel route, or production release has been changed as part of this documentation update.

NVIDIA's hosted API Catalog is intended for evaluation/prototyping; model availability and request limits vary by account/model. Configure the NVIDIA key only on the VM. See the [NVIDIA NIM API docs](https://docs.api.nvidia.com/nim/reference/llm-apis).

## Central signing

The repository now contains a central signing service in [signing-service](./signing-service/README.md).

- JKS files and passwords are uploaded once from **My App Store → İMZALAMA**.
- The service encrypts the key material at rest. The app encrypts its admin token with the Android Keystore.
- App build workflows use GitHub's short-lived OIDC identity. They do not need JKS files, signing passwords, or signing-related GitHub secrets.
- Each signing key is bound to an Android package and one or more exact GitHub repositories. My App Store can add a repository from its GitHub URL; the VM stores the registration encrypted, without editing `.env` or restarting the service.
- The same JKS must be retained for every future update of an installed package.

### Initial setup

1. Deploy the service on a private VM and expose it only through an HTTPS endpoint (for example, Cloudflare Tunnel). Do not expose its local port publicly.
2. Generate `SIGNING_ENCRYPTION_KEY` and `SIGNING_ADMIN_TOKEN` on the VM and configure the service as described in [signing-service/README.md](./signing-service/README.md).
3. In **My App Store → İMZALAMA**, enter the HTTPS service URL and admin token. For the Store's first setup, select its original JKS and use alias `hattrickssh` and package `com.dincer552.hattrickssh`.
4. Store and DYSSH GitHub Actions workflows use the shared HTTPS signer URL directly; no per-repository URL variable or signing password is required. Additional repositories are registered dynamically from My App Store.

If the currently installed Store version does not yet contain the İMZALAMA screen, install the debug APK artifact from the Actions run for this commit as a separate bootstrap app, or provision the initial key using the service API. The debug build has the `.debug` package suffix and does not replace the production app.

### Add another app key

In the same İMZALAMA screen, paste the GitHub repository URL. If its key profile is already registered on the VM, My App Store links the repository with one button. For a first-time app, select that app's existing JKS once, then enter its package name, alias and password; the VM registers the repository and encrypts the key in the same operation. Its GitHub Actions workflow must still build an unsigned release APK, request a short-lived OIDC token with `id-token: write`, and POST the APK to `/v1/sign` with the registered key ID. The existing DYSSH workflow is an integration example. See the signing-service guide.

**Important:** Never upload a replacement JKS for an already published app unless you intentionally plan a new Android package identity. Losing the old key prevents normal in-place updates.
