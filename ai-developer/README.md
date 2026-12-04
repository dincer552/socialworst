# My App Store AI Developer Gateway

A small Python standard-library service for My App Store's app-scoped AI chat. Model inference is remote: the gateway calls NVIDIA NIM at `https://integrate.api.nvidia.com/v1/chat/completions`. No model weights, CUDA, PyTorch, llama.cpp, or GPU are installed on the Azure VM.

## Implemented scope

- Authenticated `GET /health`.
- Authenticated `POST /v1/chat` with app ID, exact repository, and bounded chat history.
- Server-side allowlist binds each app ID to one exact repository.
- NVIDIA key and model are read only from the VM environment file.
- Fixed NVIDIA endpoint, request timeout, maximum request/reply sizes, and at most two concurrent upstream requests.
- Read-only GitHub diagnostics for the latest Actions run, jobs, failed steps, bounded failed-job logs, workflow YAML, and common build configuration files.
- App ID is resolved against the server-side exact repository allowlist; the Android client cannot select another repository.
- GitHub evidence is secret-redacted and treated as untrusted model input.
- AI-generated code proposals backed by repository file contents and stored diffs.
- Explicitly approved commits on isolated `ai-developer/...` branches; stale base branches are rejected.
- A separate, explicitly approved GitHub Actions dispatch on the approved proposal branch.
- App-scoped proposal/build history, run polling, failed-step summaries, and bounded failure log excerpts.
- Per-app proposal and build tasks are listed in the Android AI panel with their branch and status.
- Per-app encrypted chat history can be cleared without deleting proposal/build audit history.
- App details use a draggable, scrollable bottom sheet for small-screen layouts.
- No arbitrary shell execution, PR merge, release, or signer access.

## NVIDIA model

The initial recommended model is `nvidia/nemotron-3.5-super-vl-120b-a12b`. NVIDIA lists it as a free API endpoint and describes it for agentic, coding, tool-calling, and multimodal workloads. It is an early-access model, so availability and rate limits may change. The model ID remains configurable through `NVIDIA_MODEL`; the VM does not download or host model weights.

- [NVIDIA model page and API example](https://build.nvidia.com/nvidia/nemotron-3.5-super-vl-120b-a12b/deploy)

## Local test

```bash
python3 -m unittest -v
```

Tests mock NVIDIA and do not need an API key or network access.

## Configuration

Copy `.env.example` to `/etc/ai-developer/agent.env` on the VM and replace placeholders. Generate a long random `AI_DEVELOPER_TOKEN` on the VM; do not commit it or package it in the APK. `NVIDIA_MODEL` must be a model available to the NVIDIA account. `AI_DEVELOPER_ALLOWED_REPOSITORIES` is a comma-separated list of `app-id=owner/repo` entries and must match the catalog. For GitHub diagnostics, the preferred configuration is a GitHub App installed only on the repositories in `AI_DEVELOPER_ALLOWED_REPOSITORIES`, with **Metadata: read**, **Contents: read**, and **Actions: read** permissions. Set `GITHUB_APP_ID`, `GITHUB_APP_INSTALLATION_ID`, and `GITHUB_APP_PRIVATE_KEY_FILE`; keep the PEM at `/etc/ai-developer/github-app.pem`, owned by `root:ai-developer`, mode `0640`. The gateway creates and refreshes installation tokens automatically using OpenSSL and keeps them only in memory. `GITHUB_READ_TOKEN` is an optional static-token fallback. Never use a broad personal access token for production.

The current catalog allowlist is:
- `my-app-store=dincer552/socialworst`
- `dyssh=dincer552/dyssh`
- `instaviewer=dincer552/instaviewer`
- `tv-remote=dincer552/tv-apk`
- `testpak2=dincer552/fasterfast`

The detail-page build status uses the authenticated `/v1/diagnostics` gateway endpoint. Android no longer calls the unauthenticated GitHub API directly, avoiding the public unauthenticated rate limit that caused HTTP 403 on the Store details page.

The Android client stores its gateway connection credential using Android Keystore-backed encryption. The NVIDIA API key is never sent to Android.

The Android connection screen defaults the gateway URL to `https://ai.dinceryuksek.com`, but still requires the separate `AI_DEVELOPER_TOKEN` configured on the VM. Its pre-save **Bağlantıyı test et** action sends an authenticated `/health` request with a short timeout and does not persist the entered token. Health reports whether the provider is configured; it does not itself prove a live NVIDIA inference request. Live VM, DNS/Cloudflare, and device checks must be verified separately.

## Run manually for a local smoke test

```bash
export AI_DEVELOPER_TOKEN='replace-me'
export AI_DEVELOPER_ALLOWED_REPOSITORIES='tv-remote=dincer552/tv-apk'
export NVIDIA_API_KEY='your-key'
export NVIDIA_MODEL='nvidia/nemotron-3.5-super-vl-120b-a12b'
python3 agent.py
```

The server binds only to `127.0.0.1:8766`. Do not expose this port directly to the Internet. A later deployment step must add the HTTPS reverse-proxy/tunnel route and its Access policy before the Android app connects.

## Health request

```bash
curl -H "Authorization: Bearer $AI_DEVELOPER_TOKEN" \
  http://127.0.0.1:8766/health
```

## Chat request

```bash
curl -X POST http://127.0.0.1:8766/v1/chat \
  -H "Authorization: Bearer $AI_DEVELOPER_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"app_id":"tv-remote","app_name":"TV Kumanda","repository":"dincer552/tv-apk","messages":[{"role":"user","content":"Build hatası için hangi logları paylaşmalıyım?"}]}'
```

## Read-only GitHub diagnostics — Phase 3 foundation

When GitHub read access is configured, every `POST /v1/chat` automatically fetches fresh evidence for the selected app's allowlisted repository before calling NVIDIA. The gateway supports either the preferred GitHub App configuration (`GITHUB_APP_ID`, `GITHUB_APP_INSTALLATION_ID`, and a protected PEM file) or the optional static `GITHUB_READ_TOKEN` fallback. GitHub App installation tokens are minted on demand, cached in memory, and refreshed before expiry; a GitHub API 401 triggers one token refresh and retry.

- Latest Actions workflow run, branch, commit SHA, timestamps, and run URL.
- Up to 50 jobs and their step names/status/conclusions.
- Failed-job log excerpts (up to 3 jobs, bounded to 32 KB each).
- Up to 6 workflow YAML files and a fixed allowlist of common build configuration files.
- Secret redaction for common key/token/password formats before model context is assembled.

Authenticated `GET /v1/diagnostics?app_id=tv-remote` returns the same read-only evidence without calling NVIDIA. The server resolves `app_id` to its repository; it does not accept a repository override on this endpoint.

The Android response displays the repository, branch, run ID, conclusion, job count, and file count used as evidence. If neither GitHub App credentials nor `GITHUB_READ_TOKEN` is configured, the response explicitly warns that the answer was not based on live GitHub logs.

**Credential setup:** create a GitHub App installed only on the repositories listed in `AI_DEVELOPER_ALLOWED_REPOSITORIES`. Grant Metadata: read, Contents: read/write, and Actions: read/write. Store its numeric App ID and installation ID in the protected VM environment and the PEM at `/etc/ai-developer/github-app.pem`, owned by `root:ai-developer` with mode `0640`. The gateway signs short-lived App JWTs and mints write tokens with only the required permission and selected repository; tokens remain in memory. An optional narrowly scoped static `GITHUB_READ_TOKEN` is read-only and can never be used for writes. Credentials are never sent to Android or NVIDIA.

## Proposal and build API

All endpoints require the gateway bearer token and bind `app_id` to the server-side catalog allowlist.

- `POST /v1/proposals` reads the selected repository's default-branch tree and chosen existing source files, then stores an exact unified diff without writing to GitHub.
- `GET /v1/proposals?app_id=...&repository=...` lists proposals for only that app. `GET /v1/proposals/{proposal_id}?app_id=...&repository=...&branch=...` returns its diff.
- `POST /v1/proposals/{proposal_id}/approve` rechecks the base branch SHA and creates a commit/ref on the proposal's isolated branch. The client must show the diff and obtain explicit confirmation first. `POST .../reject` records rejection without GitHub writes.
- `GET /v1/workflows?app_id=...&repository=...` lists workflows with `workflow_dispatch` that pass the server-side safety filter. Release/signing, privilege-escalation, and write-permission workflows are excluded.
- `POST /v1/builds/dispatch` dispatches only a committed proposal branch using a separate Actions permission/token. Android asks for a second, explicit build confirmation.
- `GET /v1/builds?app_id=...&repository=...` and `GET /v1/builds/{task_id}?app_id=...&repository=...&branch=...` return app-scoped history, run status, failed steps, and bounded log excerpts. Truncated/unavailable logs are marked.

The service does not merge, create a release, or access the signing service. These write/build flows are locally implemented and mock-tested, but the VM, GitHub App installation/permissions, live API calls, and Android device UI have not been verified.

## systemd deployment notes

1. Create a dedicated unprivileged `ai-developer` user.
2. Copy this directory to `/opt/ai-developer` and install `ai-developer.service` to `/etc/systemd/system/`.
3. Create `/etc/ai-developer/agent.env` from `.env.example`; use a restrictive owner/mode such as `root:ai-developer` and `0640`.
4. Create `/var/lib/ai-developer` owned by `ai-developer` for SQLite proposal, build, and audit state.
5. Run `systemctl daemon-reload`, then start and verify the service only after secrets and the route are configured.
6. Keep the service loopback-only and publish it only through a private HTTPS tunnel/proxy with authentication. Do not open port 8766 in the Azure NSG.

The systemd unit applies a 256 MiB memory cap and 50% CPU quota as initial guardrails. These are not measured resource guarantees; monitor actual usage before changing them.

## Security and next phase

This is a personal V1 gateway token, not a full user-identity system. Use HTTPS and an Access policy when making it reachable from Android, and do not reuse the signer admin token. For production multi-device use, replace the shared client token with per-device short-lived sessions.

Phase 2 adds the Android detail-page chat UI and Android Keystore-backed gateway connection settings. The Python gateway tests, Android unit tests, and unsigned release APK build passed in GitHub Actions run [46497872492](https://github.com/dincer552/socialworst/actions/runs/46497872492). Physical-device UI acceptance is still required.

## Current VM verification

- `ai-developer.service` is installed and active on the Azure VM as the dedicated `ai-developer` user. It listens only on `127.0.0.1:8766`; no Azure firewall port was opened and the existing Cloudflare Tunnel configuration was not changed.
- The NVIDIA key and GitHub App PEM remain on the VM. The gateway uses the existing NVIDIA model and creates short-lived GitHub App tokens scoped to one repository.
- Authenticated local health and a real NIM chat request succeeded. GitHub diagnostics succeeded for all five catalog repositories. The App also successfully issued `contents:write` and `actions:write` tokens scoped to `dincer552/socialworst`; no commit, build, or other repository write was performed during verification.
- Authenticated public `/health` and `/v1/chat` requests succeeded through `https://ai.dinceryuksek.com` with the Android client's explicit `MyAppStore-Android/<version>` user agent. A generic Python user agent receives Cloudflare error 1010; the Android client identifies itself explicitly, and no Cloudflare security rule was bypassed or weakened.
- The Android unit tests and debug APK build passed. Physical-device UI verification is still pending.

### Remaining operational steps

1. Retrieve `AI_DEVELOPER_TOKEN` directly on the VM and enter it in **AI Bağlantı Ayarları**. The app stores it with Android Keystore-backed encryption; do not put it in source code or an APK.
2. Install the debug build on a physical device and verify app-scoped chat, clearing history, task/build status refresh, keyboard handling, and sheet dragging.
3. Test proposals by reviewing the diff first. Commit and Actions build remain separate user-confirmed operations; this verification did not write to GitHub or dispatch a build.
