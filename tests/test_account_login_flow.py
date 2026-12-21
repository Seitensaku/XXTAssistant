from __future__ import annotations

import json
import unittest
from unittest.mock import patch

from core.bridge import BrowserBridge, PipelineController, is_chaoxing_credential_error


class _FakeBridge(BrowserBridge):
    platform_name = "test"

    def __init__(self, *, url: str = "https://i.chaoxing.com/base", cookies=None, js_responses=None):
        self._url = url
        self._cookies = list(cookies or [])
        self._js_responses = list(js_responses or [])
        self.js_calls: list[str] = []

    def is_available(self) -> bool:
        return True

    def get_url(self) -> str:
        return self._url

    def get_chaoxing_cookies(self, timeout: float = 10.0):
        return list(self._cookies)

    def navigate(self, url: str) -> None:
        self._url = url

    def go_back(self) -> None:
        pass

    def go_forward(self) -> None:
        pass

    def reload(self) -> None:
        pass

    def eval_js(self, script: str, frame_id: str | None = None, timeout: float = 15.0):
        self.js_calls.append(script)
        if self._js_responses:
            return self._js_responses.pop(0)
        return json.dumps({"ok": True, "loggedIn": False, "isLoginPage": False})


class AccountLoginFlowTests(unittest.TestCase):
    def test_is_chaoxing_credential_error_classification(self):
        self.assertTrue(is_chaoxing_credential_error("用户名或密码错误"))
        self.assertTrue(is_chaoxing_credential_error("密码不正确"))
        self.assertTrue(is_chaoxing_credential_error("账号不存在"))
        self.assertTrue(is_chaoxing_credential_error("手机号未注册"))
        self.assertFalse(is_chaoxing_credential_error(""))
        self.assertFalse(is_chaoxing_credential_error("请完成滑块验证码"))
        self.assertFalse(is_chaoxing_credential_error("安全验证超时"))

    def test_probe_logged_in_account_from_cookies_without_saved_accounts(self):
        bridge = _FakeBridge(
            url="https://i.chaoxing.com/base",
            cookies=[{"name": "_uid", "value": "123456789"}],
            js_responses=[json.dumps({"ok": False})],
        )
        ctrl = PipelineController(bridge)
        published: list[tuple[str, dict]] = []

        with (
            patch("core.bridge.load_config", return_value={"saved_accounts": [], "last_login_username": ""}),
            patch("core.bridge.set_last_login_account") as mock_set_last,
            patch("core.bridge.event_bus.publish", side_effect=lambda t, d: published.append((t, d))),
        ):
            info = ctrl._probe_logged_in_account()

        self.assertTrue(info.get("ok"))
        self.assertTrue(info.get("loggedIn"))
        status = ctrl.get_account_status(fast_cookie_check=False)
        self.assertTrue(status["logged_in"])
        self.assertEqual(status["uid"], "123456789")
        mock_set_last.assert_not_called()
        self.assertTrue(any(t == "account_state" and d.get("logged_in") is True for t, d in published))

    def test_probe_merges_cookie_logged_in_over_stale_js_false(self):
        bridge = _FakeBridge(
            url="https://i.chaoxing.com/base",
            cookies=[{"name": "_uid", "value": "987654321"}],
            js_responses=[json.dumps({"ok": True, "loggedIn": False, "isLoginPage": False, "uid": "", "trackedUser": ""})],
        )
        ctrl = PipelineController(bridge)
        with (
            patch("core.bridge.load_config", return_value={"saved_accounts": [], "last_login_username": ""}),
            patch("core.bridge.set_last_login_account"),
            patch("core.bridge.event_bus.publish"),
        ):
            info = ctrl._probe_logged_in_account()

        self.assertTrue(info.get("ok"))
        self.assertTrue(info.get("loggedIn"))
        self.assertEqual(info.get("uid"), "987654321")

    def test_switch_account_does_not_skip_when_last_login_matches_new_untracked_session(self):
        bridge = _FakeBridge(
            url="https://i.chaoxing.com/base",
            cookies=[{"name": "_uid", "value": "111222333"}],
            js_responses=[json.dumps({"ok": True, "loggedIn": False, "isLoginPage": False, "uid": "", "trackedUser": ""})],
        )
        ctrl = PipelineController(bridge)
        started: list[tuple] = []

        class _NoopThread:
            def __init__(self, target=None, args=(), daemon=None):
                started.append((target, args))

            def start(self):
                pass

        with (
            patch(
                "core.bridge.load_config",
                return_value={
                    "saved_accounts": [{"username": "13900001111", "password": "pw", "remark": ""}],
                    "last_login_username": "13900001111",
                },
            ),
            patch("core.bridge.set_last_login_account"),
            patch("core.bridge.event_bus.publish"),
            patch("core.bridge.threading.Thread", _NoopThread),
        ):
            ok, _msg, already = ctrl.switch_account("13900001111")

        self.assertTrue(ok)
        self.assertFalse(already)
        self.assertEqual(len(started), 1)
        # args = (target_u, target_p, need_logout) -> must log out the cookie-detected session!
        self.assertEqual(started[0][1], ("13900001111", "pw", True))

    def test_run_account_switch_credential_error_emits_auth_error_without_overwriting_last_login(self):
        bridge = _FakeBridge(
            url="https://passport2.chaoxing.com/login",
            js_responses=[
                "OK",  # clear tracked cookie
                "LOGIN_SUBMITTED",  # build_auto_login_js
                json.dumps(
                    {
                        "ok": True,
                        "href": "https://passport2.chaoxing.com/login",
                        "isLoginPage": True,
                        "loggedIn": False,
                        "uid": "",
                        "trackedUser": "13800138000",
                        "loginError": "用户名或密码错误",
                    }
                ),
            ],
        )
        ctrl = PipelineController(bridge)
        published: list[tuple[str, dict]] = []

        with (
            patch(
                "core.bridge.load_config",
                return_value={
                    "saved_accounts": [{"username": "13800138000", "password": "wrong-password", "remark": "测试号"}],
                    "last_login_username": "old_user",
                },
            ),
            patch("core.bridge.set_last_login_account") as mock_set_last,
            patch("core.bridge.event_bus.publish", side_effect=lambda t, d: published.append((t, d))),
            patch("core.bridge.time.sleep", return_value=None),
        ):
            ctrl._run_account_switch("13800138000", "wrong-password", need_logout=False)

        mock_set_last.assert_not_called()
        self.assertTrue(ctrl._auto_login_attempted)
        auth_events = [d for t, d in published if t == "account_state" and d.get("auth_error")]
        self.assertEqual(len(auth_events), 1)
        evt = auth_events[0]
        self.assertFalse(evt["logged_in"])
        self.assertEqual(evt["failed_username"], "13800138000")
        self.assertEqual(evt["failed_password"], "wrong-password")
        self.assertEqual(evt["failed_remark"], "测试号")
        self.assertIn("用户名或密码错误", evt["error"])


if __name__ == "__main__":
    unittest.main()
