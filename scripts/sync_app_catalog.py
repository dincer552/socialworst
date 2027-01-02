#!/usr/bin/env python3
"""Sync My App Store catalog versions from the actual published GitHub release metadata.

Every catalogued app must publish its APK as the configured assetName and include
"Version-Code: <Android versionCode>" in the GitHub Release body. The versionName
is taken from the release tag (without the leading v). No PAT or cross-repository
write permission is required: this workflow only reads public app releases and
writes app-catalog.json in this repository.
"""
from __future__ import annotations

import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CATALOG_PATH = ROOT / "app-catalog.json"
API_ROOT = "https://api.github.com/repos"
VERSION_CODE_RE = re.compile(r"(?im)^\s*Version-Code\s*:\s*(\d+)\s*$")
PACKAGE_RE = re.compile(r"(?im)^\s*(?:[-*]\s*)?Package\s*:\s*([^\s]+)\s*$")


def request_json(url: str):
    headers = {
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "My-App-Store-Catalog-Sync",
    }
    token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, headers=headers)
    last_error = None
    for attempt in range(4):
        try:
            with urllib.request.urlopen(request, timeout=25) as response:
                return json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            last_error = error
            if error.code not in (403, 429, 500, 502, 503, 504):
                raise
            retry_after = error.headers.get("Retry-After")
            delay = int(retry_after) if retry_after and retry_after.isdigit() else 2 ** attempt
            time.sleep(min(delay, 20))
        except (urllib.error.URLError, TimeoutError) as error:
            last_error = error
            time.sleep(2 ** attempt)
    raise RuntimeError(f"GitHub API request failed after retries: {url}: {last_error}")


def latest_matching_release(app: dict) -> tuple[dict | None, str | None]:
    repository = app["repository"]
    asset_name = app["assetName"]
    # Some older preview releases used a versioned APK filename. Keep an ordered
    # allow-list so the catalog can use the real current asset until the next
    # release publishes its preferred stable filename.
    asset_names = [str(name) for name in app.get("assetNameAliases", []) if name]
    if asset_name not in asset_names:
        asset_names.insert(0, asset_name)
    url = f"{API_ROOT}/{repository}/releases?per_page=30"
    releases = request_json(url)
    if not isinstance(releases, list):
        raise RuntimeError(f"Unexpected releases response for {repository}")

    # GitHub returns releases newest-first. Include prereleases (e.g. preview apps),
    # but never draft releases.
    candidates = [release for release in releases if not release.get("draft", False)]
    candidates.sort(key=lambda item: item.get("published_at") or item.get("created_at") or "", reverse=True)

    for release in candidates:
        assets = release.get("assets") or []
        asset = next((item for name in asset_names for item in assets
                      if item.get("name") == name and item.get("state") == "uploaded"), None)
        if not asset:
            continue
        actual_asset_name = asset.get("name") or asset_name

        tag = str(release.get("tag_name") or "").strip()
        version_name = tag[1:] if tag.lower().startswith("v") else tag
        if not version_name:
            continue

        body = release.get("body") or ""
        marker = VERSION_CODE_RE.search(body)
        if not marker:
            # Old releases without a Version-Code marker are safe only when they
            # exactly match the catalog's currently verified versionName.
            if version_name == str(app.get("versionName", "")).removeprefix("v") and int(app.get("versionCode", 0)) > 0:
                return {
                    "versionCode": int(app["versionCode"]),
                    "versionName": version_name,
                    "tag": tag,
                    "asset": actual_asset_name,
                }, None
            return None, (
                f"{repository}: newest release {tag} has {asset_name}, but no "
                "Version-Code metadata; leaving catalog unchanged."
            )

        version_code = int(marker.group(1))
        if version_code <= 0:
            return None, f"{repository}: release {tag} has invalid Version-Code."
        package_marker = PACKAGE_RE.search(body)
        if not package_marker:
            return None, (
                f"{repository}: release {tag} has Version-Code but no Package "
                "metadata; leaving catalog unchanged."
            )
        if package_marker.group(1).strip() != app["packageName"]:
            return None, (
                f"{repository}: release {tag} package marker "
                f"{package_marker.group(1)!r} does not match catalog package "
                f"{app['packageName']!r}; refusing update."
            )
        return {
            "versionCode": version_code,
            "versionName": version_name,
            "tag": tag,
            "asset": actual_asset_name,
        }, None

    return None, f"{repository}: no published release contains the expected asset {asset_name!r}."


def main() -> int:
    catalog = json.loads(CATALOG_PATH.read_text(encoding="utf-8"))
    if not isinstance(catalog, list):
        raise RuntimeError("app-catalog.json must contain a JSON array")

    changed = []
    warnings = []
    for app in catalog:
        required = ("id", "repository", "assetName", "packageName")
        missing = [field for field in required if not app.get(field)]
        if missing:
            warnings.append(f"{app.get('id', '<unknown>')}: missing {', '.join(missing)}")
            continue

        latest, warning = latest_matching_release(app)
        if warning:
            warnings.append(f"{app['id']}: {warning}")
            continue
        if latest is None:
            continue

        current_code = int(app.get("versionCode", 0) or 0)
        current_name = str(app.get("versionName", "")).removeprefix("v")
        if latest["versionCode"] < current_code:
            warnings.append(
                f"{app['id']}: refusing downgrade {current_code} -> "
                f"{latest['versionCode']} ({latest['tag']})."
            )
            continue
        if latest["versionCode"] == current_code and latest["versionName"] != current_name:
            warnings.append(
                f"{app['id']}: versionCode {current_code} already exists with "
                f"versionName {current_name}; not replacing it with {latest['versionName']}."
            )
            continue

        asset_changed = latest["asset"] != app.get("assetName")
        version_changed = latest["versionCode"] > current_code or latest["versionName"] != current_name
        if version_changed or asset_changed:
            changed.append(
                f"{app['name']}: {current_name} ({current_code}) -> "
                f"{latest['versionName']} ({latest['versionCode']}) [{latest['tag']}]; "
                f"asset={app.get('assetName')} -> {latest['asset']}"
            )
            app["versionCode"] = latest["versionCode"]
            app["versionName"] = latest["versionName"]
            app["assetName"] = latest["asset"]

    if changed:
        CATALOG_PATH.write_text(json.dumps(catalog, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print("Catalog updates:")
        for item in changed:
            print(f"  UPDATED: {item}")
    else:
        print("Catalog already matches all verified releases; no file changes.")

    if warnings:
        print("Warnings (not silently guessed):")
        for warning in warnings:
            print(f"  WARNING: {warning}")

    print(f"Checked {len(catalog)} catalog entries; updated {len(changed)}.")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as error:
        print(f"ERROR: {error}", file=sys.stderr)
        raise SystemExit(1)
