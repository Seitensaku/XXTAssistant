"""Comprehensive end-to-end tests for multi-threaded downloader, system Downloads resolver,
DesktopUpdateDownloadManager, CLIInstallManager, and desktop server APIs.
"""
from __future__ import annotations

import hashlib
import http.server
import json
import os
import re
import socketserver
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from core.cli_manager import CLIInstallManager
from core.downloader import (
    DesktopUpdateDownloadManager,
    DownloadCancelledError,
    MB,
    compute_boost_target_threads,
    compute_initial_threads,
    download_file_multithreaded,
    resolve_system_downloads_dir,
    resolve_writable_update_download_dir,
)
from core.paths import event_bus

ROOT = Path(__file__).resolve().parents[1]


class _ThreadedHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


class _RangeTestServer:
    """Real local HTTP server supporting Range, redirects, ETag, throttling, and 429 injection."""

    def __init__(
        self,
        payload: bytes,
        *,
        support_range: bool = True,
        etag: str = '"v1-etag"',
        redirect_path: str | None = None,
        throttle_bps: int = 0,
        inject_429_count: int = 0,
    ) -> None:
        self.payload = payload
        self.support_range = support_range
        self.etag = etag
        self.redirect_path = redirect_path
        self.throttle_bps = throttle_bps
        self.inject_429_remaining = inject_429_count
        self.range_requests = 0
        self.lock = threading.Lock()
        self._server: _ThreadedHTTPServer | None = None
        self._thread: threading.Thread | None = None

    @property
    def base_url(self) -> str:
        assert self._server is not None
        host, port = self._server.server_address
        return f"http://{host}:{port}"

    def start(self) -> "_RangeTestServer":
        outer = self

        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, fmt: str, *args) -> None:
                return

            def do_GET(self) -> None:
                if outer.redirect_path and self.path == outer.redirect_path:
                    self.send_response(302)
                    self.send_header("Location", "/file.bin")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return

                data = outer.payload
                total = len(data)
                rng = (self.headers.get("Range") or "").strip()

                if outer.support_range and rng.lower().startswith("bytes="):
                    spec = rng[6:].split(",")[0].strip()
                    m = re.fullmatch(r"(\d+)-(\d*)", spec)
                    if not m:
                        self.send_response(416)
                        self.send_header("Content-Length", "0")
                        self.end_headers()
                        return
                    start = int(m.group(1))
                    end = int(m.group(2)) if m.group(2) else total - 1
                    end = min(end, total - 1)
                    if start >= total or end < start:
                        self.send_response(416)
                        self.send_header("Content-Range", f"bytes */{total}")
                        self.send_header("Content-Length", "0")
                        self.end_headers()
                        return

                    # Only inject 429 on real chunk requests (not 0-0 probe)
                    if not (start == 0 and end == 0):
                        with outer.lock:
                            outer.range_requests += 1
                            if outer.inject_429_remaining > 0:
                                outer.inject_429_remaining -= 1
                                self.send_response(429)
                                self.send_header("Content-Length", "0")
                                self.end_headers()
                                return

                    chunk = data[start : end + 1]
                    self.send_response(206)
                    self.send_header("Content-Type", "application/octet-stream")
                    self.send_header("Accept-Ranges", "bytes")
                    self.send_header("ETag", outer.etag)
                    self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
                    self.send_header("Content-Length", str(len(chunk)))
                    self.end_headers()
                    self._stream_bytes(chunk, throttle=not (start == 0 and end == 0))
                    return

                self.send_response(200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("ETag", outer.etag)
                self.send_header("Content-Length", str(total))
                self.end_headers()
                self._stream_bytes(data, throttle=True)

            def _stream_bytes(self, blob: bytes, *, throttle: bool) -> None:
                try:
                    if not throttle or outer.throttle_bps <= 0:
                        self.wfile.write(blob)
                        self.wfile.flush()
                        return
                    step = 16 * 1024
                    sleep_per_step = step / float(outer.throttle_bps)
                    for pos in range(0, len(blob), step):
                        self.wfile.write(blob[pos : pos + step])
                        self.wfile.flush()
                        time.sleep(sleep_per_step)
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
                    return

        self._server = _ThreadedHTTPServer(("127.0.0.1", 0), Handler)
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)
        self._thread.start()
        return self

    def stop(self) -> None:
        if self._server is not None:
            self._server.shutdown()
            self._server.server_close()
            self._server = None

    def __enter__(self) -> "_RangeTestServer":
        return self.start()

    def __exit__(self, exc_type, exc, tb) -> None:
        self.stop()


class MultiThreadDownloaderTests(unittest.TestCase):
    def test_thread_tier_and_boost_targets(self) -> None:
        self.assertEqual(compute_initial_threads(0), 1)
        self.assertEqual(compute_initial_threads(1 * MB), 1)
        self.assertEqual(compute_initial_threads(2 * MB), 4)
        self.assertEqual(compute_initial_threads(29 * MB), 4)
        self.assertEqual(compute_initial_threads(30 * MB), 6)
        self.assertEqual(compute_initial_threads(80 * MB), 6)
        self.assertEqual(compute_initial_threads(81 * MB), 8)
        self.assertEqual(compute_initial_threads(250 * MB), 8)

        self.assertEqual(compute_boost_target_threads(1), 1)
        self.assertEqual(compute_boost_target_threads(4), 8)
        self.assertEqual(compute_boost_target_threads(6), 12)
        self.assertEqual(compute_boost_target_threads(8), 16)
        self.assertEqual(compute_boost_target_threads(12), 16)

    def test_multithread_download_with_redirect_and_sha256_integrity(self) -> None:
        payload = os.urandom(3 * MB + 12345)
        expected_sha = hashlib.sha256(payload).hexdigest()
        with _RangeTestServer(payload, redirect_path="/latest") as srv, tempfile.TemporaryDirectory() as td:
            part = Path(td) / "app.exe.xxtdownload"
            res = download_file_multithreaded(
                f"{srv.base_url}/latest",
                part,
                hash_algo="sha256",
            )
            self.assertTrue(res.used_multithread)
            self.assertEqual(res.initial_threads, 4)
            self.assertEqual(res.downloaded_bytes, len(payload))
            self.assertEqual(res.digest, expected_sha)
            self.assertEqual(hashlib.sha256(part.read_bytes()).hexdigest(), expected_sha)
            self.assertFalse(Path(f"{part}.meta.json").exists())
            self.assertGreaterEqual(srv.range_requests, 4)

    def test_slow_speed_boost_splits_chunks_without_corruption(self) -> None:
        payload = os.urandom(5 * MB + 4321)
        expected_sha = hashlib.sha256(payload).hexdigest()
        # 120 KB/s per connection -> 4 threads = ~480 KB/s (< 1 MB/s total and < 150 KB/s per thread)
        with _RangeTestServer(payload, throttle_bps=110 * 1024) as srv, tempfile.TemporaryDirectory() as td:
            part = Path(td) / "slow.bin.xxtdownload"
            res = download_file_multithreaded(
                f"{srv.base_url}/file.bin",
                part,
                hash_algo="sha256",
                slow_boost_enabled=True,
                slow_boost_sustained_sec=0.35,
                slow_boost_total_bps=1 * MB,
                slow_boost_per_thread_bps=160 * 1024,
                slow_boost_min_remaining=1 * MB,
                min_split_bytes=256 * 1024,
            )
            self.assertTrue(res.used_multithread)
            self.assertTrue(res.boosted)
            self.assertGreater(res.peak_threads, res.initial_threads)
            self.assertEqual(res.digest, expected_sha)
            self.assertEqual(hashlib.sha256(part.read_bytes()).hexdigest(), expected_sha)

    def test_rate_limit_429_retries_and_disables_boost(self) -> None:
        payload = os.urandom(3 * MB + 777)
        expected_sha = hashlib.sha256(payload).hexdigest()
        with _RangeTestServer(payload, inject_429_count=2) as srv, tempfile.TemporaryDirectory() as td:
            part = Path(td) / "rl.bin.xxtdownload"
            res = download_file_multithreaded(
                f"{srv.base_url}/file.bin",
                part,
                hash_algo="sha256",
                slow_boost_enabled=True,
                slow_boost_sustained_sec=0.2,
            )
            self.assertTrue(res.used_multithread)
            self.assertFalse(res.boosted)
            self.assertEqual(res.digest, expected_sha)

    def test_single_thread_fallback_when_range_unsupported(self) -> None:
        payload = os.urandom(2 * MB + 999)
        expected_sha = hashlib.sha256(payload).hexdigest()
        with _RangeTestServer(payload, support_range=False) as srv, tempfile.TemporaryDirectory() as td:
            part = Path(td) / "fallback.bin.xxtdownload"
            res = download_file_multithreaded(
                f"{srv.base_url}/file.bin",
                part,
                hash_algo="sha256",
            )
            self.assertFalse(res.used_multithread)
            self.assertEqual(res.initial_threads, 1)
            self.assertEqual(res.digest, expected_sha)

    def test_pause_resume_and_etag_change_invalidation(self) -> None:
        payload_v1 = os.urandom(4 * MB + 555)
        sha_v1 = hashlib.sha256(payload_v1).hexdigest()
        with _RangeTestServer(payload_v1, etag='"etag-v1"', throttle_bps=220 * 1024) as srv, tempfile.TemporaryDirectory() as td:
            part = Path(td) / "resume.bin.xxtdownload"
            cancel = threading.Event()

            def _pause_midway(prog) -> None:
                if prog.downloaded_bytes >= 512 * 1024:
                    cancel.set()

            with self.assertRaises(DownloadCancelledError):
                download_file_multithreaded(
                    f"{srv.base_url}/file.bin",
                    part,
                    cancel_event=cancel,
                    on_progress=_pause_midway,
                )

            meta_path = Path(f"{part}.meta.json")
            self.assertTrue(part.is_file())
            self.assertTrue(meta_path.is_file())
            meta_before = json.loads(meta_path.read_text(encoding="utf-8"))
            saved_bytes = sum(c["downloaded"] for c in meta_before["chunks"])
            self.assertGreater(saved_bytes, 0)

            # Resume same ETag at full speed
            srv.throttle_bps = 0
            res = download_file_multithreaded(
                f"{srv.base_url}/file.bin",
                part,
                resume=True,
                hash_algo="sha256",
            )
            self.assertEqual(res.digest, sha_v1)
            self.assertFalse(meta_path.exists())

            # Now test ETag mismatch invalidation during resume
            part2 = Path(td) / "etag_change.bin.xxtdownload"
            srv.throttle_bps = 220 * 1024
            cancel2 = threading.Event()
            with self.assertRaises(DownloadCancelledError):
                download_file_multithreaded(
                    f"{srv.base_url}/file.bin",
                    part2,
                    cancel_event=cancel2,
                    on_progress=lambda p: cancel2.set() if p.downloaded_bytes >= 400 * 1024 else None,
                )
            # Server updates payload and ETag
            payload_v2 = os.urandom(4 * MB + 555)
            sha_v2 = hashlib.sha256(payload_v2).hexdigest()
            srv.payload = payload_v2
            srv.etag = '"etag-v2"'
            srv.throttle_bps = 0
            res2 = download_file_multithreaded(
                f"{srv.base_url}/file.bin",
                part2,
                resume=True,
                hash_algo="sha256",
            )
            self.assertEqual(res2.digest, sha_v2)

    def test_system_downloads_dir_and_permission_fallback(self) -> None:
        sys_dl = resolve_system_downloads_dir()
        self.assertTrue(str(sys_dl).strip())
        with patch("core.downloader._probe_dir_writable", return_value=(False, "no permission")):
            fb_dir, used_fb, reason = resolve_writable_update_download_dir()
            self.assertTrue(used_fb)
            self.assertEqual(reason, "no permission")
            self.assertTrue(fb_dir.is_dir())

    def test_desktop_update_manager_full_lifecycle_and_safe_delete(self) -> None:
        payload = os.urandom(2 * MB + 2048)
        expected_sha = hashlib.sha256(payload).hexdigest()
        sub = event_bus.subscribe()
        try:
            with _RangeTestServer(payload) as srv, tempfile.TemporaryDirectory() as td:
                dl_dir = Path(td)
                unrelated_user_file = dl_dir / "user_important.pdf"
                unrelated_user_file.write_bytes(b"keep-me")

                mgr = DesktopUpdateDownloadManager()
                with patch(
                    "core.downloader.resolve_writable_update_download_dir",
                    return_value=(dl_dir, False, ""),
                ):
                    ok, _, rec = mgr.start_download(
                        url=f"{srv.base_url}/file.bin",
                        version="2.5.0",
                        filename="XXTAssistant_v2.5.0_x64_Windows.exe",
                        display_name="XXT助手 Windows 主程序",
                    )
                    self.assertTrue(ok)
                    self.assertEqual(rec["status"], "DOWNLOADING")

                # Wait for completion
                deadline = time.time() + 15.0
                final_rec = None
                while time.time() < deadline:
                    recs = mgr.get_records()
                    if recs and recs[0]["status"] == "COMPLETED":
                        final_rec = recs[0]
                        break
                    time.sleep(0.05)

                self.assertIsNotNone(final_rec)
                assert final_rec is not None
                saved_file = Path(final_rec["filePath"])
                self.assertTrue(saved_file.is_file())
                self.assertEqual(saved_file.parent, dl_dir)
                self.assertEqual(hashlib.sha256(saved_file.read_bytes()).hexdigest(), expected_sha)

                # Verify SSE emitted just_completed event
                completed_evts = []
                while not sub.empty():
                    evt = sub.get_nowait()
                    if evt.get("type") == "app_update_download" and evt.get("data", {}).get("just_completed"):
                        completed_evts.append(evt["data"]["just_completed"])
                self.assertGreaterEqual(len(completed_evts), 1)
                self.assertEqual(completed_evts[-1]["version"], "2.5.0")

                # Test launch_installer triggers request_app_exit cleanly
                exit_called = threading.Event()

                class _FakeBridge:
                    def request_app_exit(self) -> bool:
                        exit_called.set()
                        return True

                with patch("os.startfile" if os.name == "nt" else "subprocess.Popen") as launcher_mock:
                    ok_inst, _ = mgr.launch_installer("main", bridge=_FakeBridge(), exit_app=True)
                    self.assertTrue(ok_inst)
                    launcher_mock.assert_called_once()
                self.assertTrue(exit_called.wait(timeout=2.0))

                # Delete record: removes ONLY our downloaded installer, preserves user's own file
                ok_del, _ = mgr.delete("main")
                self.assertTrue(ok_del)
                self.assertFalse(saved_file.exists())
                self.assertTrue(unrelated_user_file.is_file())
                self.assertEqual(mgr.get_records(), [])
        finally:
            event_bus.unsubscribe(sub)

    def test_cli_installer_uses_multithreaded_download_with_hash(self) -> None:
        payload = os.urandom(2 * MB + 1024)
        expected_sha = hashlib.sha256(payload).hexdigest()
        with _RangeTestServer(payload) as srv, tempfile.TemporaryDirectory() as td:
            mgr = CLIInstallManager()
            dest_part = Path(td) / "claude.download.part"
            digest = mgr._download("claude", f"{srv.base_url}/file.bin", dest_part, hash_algo="sha256")
            self.assertEqual(digest, expected_sha)
            self.assertEqual(hashlib.sha256(dest_part.read_bytes()).hexdigest(), expected_sha)
            self.assertGreaterEqual(srv.range_requests, 4)

    def test_macos_info_plist_contains_downloads_usage_description(self) -> None:
        script_text = (ROOT / "build_macos_app.sh").read_text(encoding="utf-8")
        self.assertIn("NSDownloadsFolderUsageDescription", script_text)

    def test_frontend_contains_update_ready_modal_and_inapp_start(self) -> None:
        html = (ROOT / "web" / "index.html").read_text(encoding="utf-8")
        js = (ROOT / "web" / "app.js").read_text(encoding="utf-8")
        self.assertIn("modalDesktopUpdateReady", html)
        self.assertIn("新版本已就绪", html)
        self.assertIn("/api/app/update-downloads/start", js)
        self.assertIn("/api/app/update-downloads/install", js)
        self.assertIn("app_update_download", js)

    def test_desktop_manager_rapid_pause_and_resume_completes_cleanly(self) -> None:
        payload = os.urandom(3 * MB + 1111)
        expected_sha = hashlib.sha256(payload).hexdigest()
        with _RangeTestServer(payload, throttle_bps=260 * 1024) as srv, tempfile.TemporaryDirectory() as td:
            dl_dir = Path(td)
            mgr = DesktopUpdateDownloadManager()
            with patch(
                "core.downloader.resolve_writable_update_download_dir",
                return_value=(dl_dir, False, ""),
            ):
                ok, _, _ = mgr.start_download(
                    url=f"{srv.base_url}/file.bin",
                    version="2.6.0",
                    filename="XXTAssistant_v2.6.0_x64_Windows.exe",
                )
                self.assertTrue(ok)
                # Wait briefly until partial data has flowed, then immediately pause & resume back-to-back
                deadline = time.time() + 10.0
                while time.time() < deadline:
                    recs = mgr.get_records()
                    if recs and recs[0]["downloadedBytes"] >= 200 * 1024:
                        break
                    time.sleep(0.05)

                ok_p, _ = mgr.pause("main")
                self.assertTrue(ok_p)
                srv.throttle_bps = 0
                ok_r, _ = mgr.resume("main")
                self.assertTrue(ok_r)

                deadline = time.time() + 15.0
                final_rec = None
                while time.time() < deadline:
                    recs = mgr.get_records()
                    if recs and recs[0]["status"] == "COMPLETED":
                        final_rec = recs[0]
                        break
                    time.sleep(0.05)

                self.assertIsNotNone(final_rec)
                assert final_rec is not None
                saved = Path(final_rec["filePath"])
                self.assertEqual(hashlib.sha256(saved.read_bytes()).hexdigest(), expected_sha)
                mgr.shutdown()

    def test_server_update_download_routes_roundtrip(self) -> None:
        import urllib.request
        from core.bridge import NullBrowserBridge, PipelineController
        from core.server import NeoAppServer

        payload = os.urandom(2 * MB + 512)
        expected_sha = hashlib.sha256(payload).hexdigest()
        bridge = NullBrowserBridge()
        controller = PipelineController(bridge)
        server = NeoAppServer(controller, host="127.0.0.1", port=0)
        base_url = server.start()
        try:
            with _RangeTestServer(payload) as dl_srv, tempfile.TemporaryDirectory() as td:
                dl_dir = Path(td)
                with (
                    patch("core.server._WINDOWS_UPDATE_ALLOWED_PREFIX", dl_srv.base_url),
                    patch(
                        "core.downloader.resolve_writable_update_download_dir",
                        return_value=(dl_dir, False, ""),
                    ),
                ):
                    req = urllib.request.Request(
                        f"{base_url}/api/app/update-downloads/start",
                        data=json.dumps(
                            {
                                "id": "route_test",
                                "url": f"{dl_srv.base_url}/file.bin",
                                "version": "2.6.1",
                                "filename": "XXTAssistant_v2.6.1_x64_Windows.exe",
                            }
                        ).encode("utf-8"),
                        headers={"Content-Type": "application/json"},
                        method="POST",
                    )
                    with urllib.request.urlopen(req, timeout=5) as resp:
                        body = json.loads(resp.read().decode("utf-8"))
                    self.assertTrue(body["ok"])

                    deadline = time.time() + 15.0
                    completed = None
                    while time.time() < deadline:
                        with urllib.request.urlopen(f"{base_url}/api/app/update-downloads", timeout=5) as resp:
                            lst = json.loads(resp.read().decode("utf-8"))
                        hit = next((r for r in lst.get("records", []) if r.get("id") == "route_test"), None)
                        if hit and hit.get("status") == "COMPLETED":
                            completed = hit
                            break
                        time.sleep(0.05)

                    self.assertIsNotNone(completed)
                    assert completed is not None
                    self.assertEqual(
                        hashlib.sha256(Path(completed["filePath"]).read_bytes()).hexdigest(),
                        expected_sha,
                    )

                    del_req = urllib.request.Request(
                        f"{base_url}/api/app/update-downloads/delete",
                        data=json.dumps({"id": "route_test"}).encode("utf-8"),
                        headers={"Content-Type": "application/json"},
                        method="POST",
                    )
                    with urllib.request.urlopen(del_req, timeout=5) as resp:
                        del_body = json.loads(resp.read().decode("utf-8"))
                    self.assertTrue(del_body["ok"])
        finally:
            server.stop()


if __name__ == "__main__":
    unittest.main()
