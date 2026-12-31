"""Regression tests for latest release Summary propagation (Cloudflare Function + Windows)."""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import unittest
from pathlib import Path
from unittest.mock import patch

from core.server import check_desktop_app_update, check_windows_app_update

ROOT = Path(__file__).resolve().parents[1]
FUNCTIONS_JS = ROOT / "functions" / "download" / "files" / "[[name]].js"


class _FakeUrlopenResponse:
    def __init__(self, payload: dict) -> None:
        self._raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")

    def read(self) -> bytes:
        return self._raw

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, tb):
        return False


class WindowsUpdateSummaryTests(unittest.TestCase):
    def _call(self, payload: dict) -> dict:
        with (
            patch("core.server.get_local_app_version", return_value="2.0.0"),
            patch(
                "core.server.urllib.request.urlopen",
                return_value=_FakeUrlopenResponse(payload),
            ) as mocked,
        ):
            info = check_windows_app_update(timeout_sec=3)
        mocked.assert_called_once()
        return info

    def test_passes_latest_summary_from_versions_json(self):
        info = self._call(
            {
                "ok": True,
                "latest_tag": "v2.5.0",
                "latest_version": "2.5.0",
                "latest_summary": "  Faster downloads and English release notes  ",
                "files": {
                    "XXTAssistant-Windows.exe": {
                        "filename": "XXTAssistant_v2.5.0_x64_windows.exe",
                        "version": "2.5.0",
                        "url": "https://xxt.reistone.top/download/files/v2.5.0/XXTAssistant_v2.5.0_x64_windows.exe",
                    }
                },
            }
        )
        self.assertTrue(info["ok"])
        self.assertTrue(info["update_available"])
        self.assertEqual(info["latest_version"], "2.5.0")
        self.assertEqual(info["latest_summary"], "Faster downloads and English release notes")

    def test_latest_summary_empty_when_missing_or_blank(self):
        for payload_summary in (None, "", "   "):
            with self.subTest(latest_summary=payload_summary):
                payload = {
                    "ok": True,
                    "latest_tag": "v2.5.0",
                    "latest_version": "2.5.0",
                    "files": {
                        "XXTAssistant-Windows.exe": {
                            "filename": "XXTAssistant_v2.5.0_x64_windows.exe",
                            "version": "2.5.0",
                            "url": "https://xxt.reistone.top/download/files/v2.5.0/XXTAssistant_v2.5.0_x64_windows.exe",
                        }
                    },
                }
                if payload_summary is not None:
                    payload["latest_summary"] = payload_summary
                info = self._call(payload)
                self.assertTrue(info["ok"])
                self.assertEqual(info["latest_summary"], "")

    def test_passes_latest_summary_when_windows_asset_missing(self):
        info = self._call(
            {
                "ok": True,
                "latest_tag": "v3.0.0",
                "latest_version": "3.0.0",
                "latest_summary": "Fresh release summary",
                "files": {},
            }
        )
        self.assertTrue(info["ok"])
        self.assertFalse(info["update_available"])
        self.assertEqual(info["latest_version"], "3.0.0")
        self.assertEqual(info["latest_summary"], "Fresh release summary")

    def test_macos_desktop_update_matches_dmg_alias(self):
        payload = {
            "ok": True,
            "latest_tag": "v2.5.0",
            "latest_version": "2.5.0",
            "latest_summary": "macOS auto-update ready",
            "files": {
                "XXTAssistant-macOS.dmg": {
                    "filename": "XXTAssistant_v2.5.0_arm64_macOS.dmg",
                    "version": "2.5.0",
                    "url": "https://xxt.reistone.top/download/files/v2.5.0/XXTAssistant_v2.5.0_arm64_macOS.dmg",
                }
            },
        }
        with (
            patch("core.server.get_local_app_version", return_value="2.4.0"),
            patch(
                "core.server.urllib.request.urlopen",
                return_value=_FakeUrlopenResponse(payload),
            ),
        ):
            info = check_desktop_app_update(timeout_sec=3, platform_name="darwin")
        self.assertTrue(info["ok"])
        self.assertEqual(info["platform"], "macos")
        self.assertEqual(info["app_name"], "XXT助手 macOS 主程序")
        self.assertTrue(info["update_available"])
        self.assertEqual(info["latest_version"], "2.5.0")
        self.assertEqual(info["filename"], "XXTAssistant_v2.5.0_arm64_macOS.dmg")
        self.assertEqual(
            info["download_url"],
            "https://xxt.reistone.top/download/files/v2.5.0/XXTAssistant_v2.5.0_arm64_macOS.dmg",
        )


JS_VERIFY_SCRIPT = r"""
import fs from "node:fs";

const jsPath = process.env.FUNCTIONS_JS_PATH;
let source = fs.readFileSync(jsPath, "utf8");
source = source.replace(/export\s+async\s+function\s+onRequest/, "async function onRequest");
source += "\nexport { extractReleaseSummary, fetchRecentReleasesFromWeb, handleVersionsJson };\n";
const mod = await import("data:text/javascript;base64," + Buffer.from(source, "utf8").toString("base64"));

function assertEqual(actual, expected, label) {
  if (actual !== expected) {
    throw new Error(`${label}: expected ${JSON.stringify(expected)}, got ${JSON.stringify(actual)}`);
  }
}
function assertTrue(cond, label) {
  if (!cond) throw new Error(label);
}

const { extractReleaseSummary, fetchRecentReleasesFromWeb, handleVersionsJson } = mod;

// extractReleaseSummary: English/Chinese colon, case-insensitive, bold, multi-line last, truncation, empty.
assertEqual(extractReleaseSummary("Summary: Improved performance"), "Improved performance", "english colon");
assertEqual(extractReleaseSummary("Summary：中文冒号简介"), "中文冒号简介", "chinese colon");
assertEqual(extractReleaseSummary("summary: lower case"), "lower case", "lowercase keyword");
assertEqual(extractReleaseSummary("SUMMARY: UPPER CASE"), "UPPER CASE", "uppercase keyword");
assertEqual(extractReleaseSummary("- **Summary: Bold summary**"), "Bold summary", "bold summary");
assertEqual(extractReleaseSummary("**Summary:** Bold label only"), "Bold label only", "bold label only");
assertEqual(
  extractReleaseSummary("Summary: first line\r\nother text\n  Summary: last line  "),
  "last line",
  "last matching line",
);
assertEqual(extractReleaseSummary("Features: no summary keyword here\nThe End"), "", "no summary -> empty");
const longSummary = "A".repeat(250);
assertEqual(extractReleaseSummary("Summary: " + longSummary).length, 200, "truncate to 200 chars");
assertEqual(extractReleaseSummary("Summary: " + longSummary), "A".repeat(200), "truncated content");

// fetchRecentReleasesFromWeb: atom content -> entity unescape + block tags/newlines + tag stripping.
const atomXml = `<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom">
  <entry>
    <title>v2.4.0</title>
    <updated>2026-01-02T03:04:05Z</updated>
    <link href="https://github.com/Seitensaku/XXTAssistant/releases/tag/v2.4.0" />
    <content type="html">&lt;p&gt;Line1&lt;br/&gt;Line2&lt;/p&gt;&lt;ul&gt;&lt;li&gt;Summary: Fast &amp; stable &#x4E2D;&#25991; &#39;quoted&#39;&lt;/li&gt;&lt;/ul&gt;</content>
  </entry>
</feed>`;
const expandedHtml = `<li><a href="/Seitensaku/XXTAssistant/releases/download/v2.4.0/XXTAssistant-Windows.exe">asset</a><time datetime="2026-01-02T03:04:05Z"></time></li>`;
const nativeFetch = globalThis.fetch;
globalThis.fetch = async (url) => {
  const target = String(url);
  if (target.endsWith("/releases/latest")) {
    return { ok: false, headers: { get: () => "https://github.com/Seitensaku/XXTAssistant/releases/tag/v2.4.0" } };
  }
  if (target.endsWith("/releases.atom")) {
    return { ok: true, text: async () => atomXml };
  }
  if (target.includes("/releases/expanded_assets/")) {
    return { ok: true, text: async () => expandedHtml };
  }
  throw new Error("unexpected fetch: " + target);
};
const webReleases = await fetchRecentReleasesFromWeb();
assertTrue(Array.isArray(webReleases) && webReleases.length === 1, "web releases parsed");
assertEqual(webReleases[0].body, "Line1\nLine2\nSummary: Fast & stable 中文 'quoted'", "atom body extraction");
globalThis.fetch = nativeFetch;

// handleVersionsJson: latest_summary comes only from the latest formal release.
async function callVersions(releases) {
  globalThis.fetch = async () => ({ ok: true, json: async () => releases });
  const resp = await handleVersionsJson(
    { url: "https://xxt.reistone.top/download/files/versions.json", method: "GET" },
    {},
  );
  return resp.json();
}

const asset = (version) => [
  {
    name: `XXTAssistant_v${version}_x64_windows.exe`,
    browser_download_url: `https://github.com/Seitensaku/XXTAssistant/releases/download/v${version}/XXTAssistant_v${version}_x64_windows.exe`,
    size: 1,
  },
  {
    name: `XXTAssistant_v${version}_arm64_macOS.dmg`,
    browser_download_url: `https://github.com/Seitensaku/XXTAssistant/releases/download/v${version}/XXTAssistant_v${version}_arm64_macOS.dmg`,
    size: 2,
  },
];
const withSummary = await callVersions([
  {
    tag_name: "v2.4.0",
    name: "v2.4.0",
    draft: false,
    prerelease: false,
    published_at: "2026-01-02T03:04:05Z",
    body: "## Notes\n**Summary: Latest release summary**\n- Summary：最终英文关键词简介\nOther line",
    assets: asset("2.4.0"),
  },
  {
    tag_name: "v2.3.0",
    name: "v2.3.0",
    draft: false,
    prerelease: false,
    published_at: "2025-12-01T00:00:00Z",
    body: "Summary: old version summary must not win",
    assets: asset("2.3.0"),
  },
]);
assertEqual(withSummary.latest_version, "2.4.0", "latest version");
assertEqual(withSummary.latest_summary, "最终英文关键词简介", "latest summary from latest formal release");
assertTrue(Boolean(withSummary.files["XXTAssistant-macOS.dmg"]), "macOS alias present in versions.json");
assertEqual(
  withSummary.files["XXTAssistant-macOS.dmg"].filename,
  "XXTAssistant_v2.4.0_arm64_macOS.dmg",
  "macOS alias maps to arm64 dmg",
);

const noSummaryLatest = await callVersions([
  {
    tag_name: "v2.5.0",
    name: "v2.5.0",
    draft: false,
    prerelease: false,
    published_at: "2026-02-02T03:04:05Z",
    body: "Features: no summary keyword on newest release",
    assets: asset("2.5.0"),
  },
  {
    tag_name: "v2.4.0",
    name: "v2.4.0",
    draft: false,
    prerelease: false,
    published_at: "2026-01-02T03:04:05Z",
    body: "Summary: older summary must not fall back",
    assets: asset("2.4.0"),
  },
]);
assertEqual(noSummaryLatest.latest_version, "2.5.0", "no-summary latest version");
assertEqual(noSummaryLatest.latest_summary, "", "no fallback to older release summary");

console.log("JS_UPDATE_SUMMARY_CHECKS_PASSED");
"""


class FunctionsReleaseSummaryTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which("node"), "node is not installed")
    def test_js_extract_summary_and_versions_json_with_node(self):
        self.assertTrue(FUNCTIONS_JS.is_file(), f"missing {FUNCTIONS_JS}")
        node = shutil.which("node")
        env = dict(os.environ)
        env["FUNCTIONS_JS_PATH"] = str(FUNCTIONS_JS)
        proc = subprocess.run(
            [node, "--input-type=module", "-e", JS_VERIFY_SCRIPT],
            cwd=str(ROOT),
            env=env,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=30,
        )
        self.assertEqual(
            proc.returncode,
            0,
            f"node verification failed.\nstdout:\n{proc.stdout}\nstderr:\n{proc.stderr}",
        )
        self.assertIn("JS_UPDATE_SUMMARY_CHECKS_PASSED", proc.stdout)


if __name__ == "__main__":
    unittest.main()
