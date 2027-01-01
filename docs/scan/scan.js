(() => {
  const $ = (id) => document.getElementById(id);
  const DEFAULT_API_ORIGIN = "https://qd.xxt.reistone.top";

  function normalizeApiOrigin(raw) {
    const s = String(raw || "").trim().replace(/\/+$/, "");
    if (!s) return DEFAULT_API_ORIGIN;
    try {
      const parsed = new URL(s.startsWith("http://") || s.startsWith("https://") ? s : `https://${s}`);
      if (parsed.protocol !== "https:" && parsed.protocol !== "http:") return DEFAULT_API_ORIGIN;
      return parsed.origin;
    } catch (_) {
      return DEFAULT_API_ORIGIN;
    }
  }

  function parseParams() {
    const u = new URL(window.location.href);
    let roomId = u.searchParams.get("r") || "";
    const token = u.searchParams.get("t") || "";
    const apiOrigin = normalizeApiOrigin(u.searchParams.get("api") || "");
    const m = u.pathname.match(/\/s\/([A-Za-z0-9_-]{8,24})/);
    if (!roomId && m) {
      roomId = m[1];
    }
    return { roomId, token, apiOrigin };
  }

  function extractEnc(raw) {
    const txt = String(raw || "").trim();
    if (!txt) return "";
    const m1 = txt.match(/[?&]enc=([A-Za-z0-9_%-]+)/);
    if (m1) {
      try {
        return decodeURIComponent(m1[1]).trim();
      } catch (_) {
        return m1[1].trim();
      }
    }
    const m2 = txt.match(/enc[=:]\s*([A-Za-z0-9_-]{8,160})/i);
    if (m2) return m2[1].trim();
    if (!txt.includes("://") && !txt.includes("&") && /^[A-Za-z0-9_%-]{8,160}$/.test(txt)) {
      return txt;
    }
    return "";
  }

  const { roomId, token, apiOrigin } = parseParams();

  let ws = null;
  let wsConnected = false;
  let expiresAt = 0;
  let roomClosed = false;
  let mediaStream = null;
  let scanTimer = null;
  let metaPollTimer = null;
  let countdownTimer = null;
  let frameCount = 0;
  let busyFrame = false;
  let nativeDetector = null;
  const sentEncAttempts = new Map();
  const MAX_SAME_ENC = 2;

  const offCanvas = document.createElement("canvas");
  const offCtx = offCanvas.getContext("2d", { willReadFrequently: true });

  try {
    if ("BarcodeDetector" in window) {
      nativeDetector = new window.BarcodeDetector({ formats: ["qr_code"] });
    }
  } catch (_) {
    nativeDetector = null;
  }

  function setStatus(text, tone = "") {
    const bar = $("statusBar");
    bar.classList.remove("ok", "warn", "err");
    if (tone) bar.classList.add(tone);
    $("statusText").textContent = text;
  }

  function showTerminal(icon, title, desc) {
    roomClosed = true;
    stopCamera();
    if (ws) {
      try {
        ws.close();
      } catch (_) {}
      ws = null;
    }
    if (metaPollTimer) clearInterval(metaPollTimer);
    $("scannerCard").classList.add("hidden");
    $("resultCard").classList.remove("hidden");
    $("resultIcon").textContent = icon;
    $("resultTitle").textContent = title;
    $("resultDesc").textContent = desc;
    $("countdownPill").textContent = icon === "✅" ? "已完成" : "已结束";
  }

  function updateCourseHeader(data) {
    const course = String(data.course_name || "").trim();
    if (course) {
      $("pageTitle").textContent = `代签：${course}`;
      $("courseSub").textContent = `正在帮好友完成《${course}》的二维码签到`;
      document.title = `代签：${course} · XXT助手`;
    } else {
      $("pageTitle").textContent = "好友二维码代签";
      $("courseSub").textContent = "请扫描教室大屏的学习通签到二维码";
    }
    if (data.expires_at) {
      expiresAt = Number(data.expires_at);
    }
  }

  function startCountdown() {
    if (countdownTimer) clearInterval(countdownTimer);
    const tick = () => {
      if (roomClosed) return;
      if (!expiresAt) return;
      const sec = Math.max(0, Math.ceil((expiresAt - Date.now()) / 1000));
      const m = String(Math.floor(sec / 60)).padStart(2, "0");
      const s = String(sec % 60).padStart(2, "0");
      $("countdownPill").textContent = `剩余 ${m}:${s}`;
      if (sec <= 0) {
        showTerminal("⌛", "代签链接已过期", "该临时链接超过有效时间已自动销毁，如需签到请让好友重新生成链接。");
      }
    };
    tick();
    countdownTimer = setInterval(tick, 1000);
  }

  async function submitEnc(enc, forceOnce = false) {
    if (roomClosed || !enc) return;
    const prevCount = sentEncAttempts.get(enc) || 0;
    if (!forceOnce && prevCount >= MAX_SAME_ENC) return;
    sentEncAttempts.set(enc, prevCount + 1);

    setStatus("已识别签到二维码，正在发给好友客户端...", "warn");

    if (ws && wsConnected && ws.readyState === WebSocket.OPEN) {
      try {
        ws.send(JSON.stringify({ type: "enc", enc }));
        return;
      } catch (_) {}
    }

    try {
      const resp = await fetch(
        `${apiOrigin}/api/rooms/${encodeURIComponent(roomId)}/enc?t=${encodeURIComponent(token)}`,
        {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ enc }),
        }
      );
      const data = await resp.json();
      if (!resp.ok || !data.ok) {
        if (data.error === "expired" || data.error === "cancelled") {
          showTerminal("⌛", "链接已失效", data.message || "本次代签已结束");
        } else {
          setStatus(data.message || "提交失败，请重试", "err");
        }
      } else if (data.status === "signed") {
        showTerminal("✅", "已帮好友签到成功！", data.message || "对方客户端已完成签到，现在可以关闭本页面。");
      } else {
        setStatus(data.message || "已发送给好友客户端，等待学习通确认...", "warn");
      }
    } catch (_) {
      setStatus("网络波动，请保持对准屏幕自动重试...", "err");
    }
  }

  function handleRoomMessage(msg) {
    if (!msg || typeof msg !== "object") return;
    if (msg.type === "init") {
      updateCourseHeader(msg);
      if (msg.status === "signed") {
        showTerminal("✅", "已完成签到", msg.status_message || "好友已完成本次签到。");
        return;
      }
      if (msg.status === "expired" || msg.status === "cancelled") {
        showTerminal("⌛", "链接已失效", msg.status_message || "本次代签已结束。");
        return;
      }
      setStatus("已连接好友客户端，请对准教室签到二维码", "ok");
      return;
    }
    if (msg.type === "ack") {
      setStatus(msg.message || "已传给好友客户端，等待学习通确认...", "warn");
      return;
    }
    if (msg.type === "result" || msg.type === "status") {
      const st = String(msg.status || "");
      const text = String(msg.message || "");
      if (st === "signed") {
        showTerminal("✅", "已帮好友签到成功！", text || "好友本地客户端已确认签到成功，现在可以关闭本页面。");
        return;
      }
      if (st === "expired") {
        showTerminal("⌛", "代签链接已过期", text || "链接已过期并自动销毁。");
        return;
      }
      if (st === "cancelled") {
        showTerminal("🛑", "代签已取消", text || "好友已取消本次代签。");
        return;
      }
      if (st === "retry") {
        setStatus(text || "当前二维码未成功或已过期，请继续对准屏幕等待刷新...", "warn");
        return;
      }
      if (st === "failed") {
        setStatus(text || "本次提交未成功，请继续对准二维码重试", "err");
      }
    }
  }

  function connectWebSocket() {
    if (roomClosed) return;
    const apiParsed = new URL(apiOrigin);
    const proto = apiParsed.protocol === "https:" ? "wss:" : "ws:";
    const wsUrl = `${proto}//${apiParsed.host}/api/rooms/${encodeURIComponent(roomId)}/ws?t=${encodeURIComponent(token)}`;
    try {
      ws = new WebSocket(wsUrl);
      ws.onopen = () => {
        wsConnected = true;
        setStatus("实时通道已连接，请对准教室签到二维码", "ok");
      };
      ws.onmessage = (e) => {
        try {
          handleRoomMessage(JSON.parse(e.data));
        } catch (_) {}
      };
      ws.onclose = () => {
        wsConnected = false;
        if (!roomClosed) {
          setTimeout(connectWebSocket, 1800);
        }
      };
      ws.onerror = () => {
        wsConnected = false;
      };
    } catch (_) {
      wsConnected = false;
    }
  }

  async function fetchMetaOnce() {
    try {
      const resp = await fetch(
        `${apiOrigin}/api/rooms/${encodeURIComponent(roomId)}/meta?t=${encodeURIComponent(token)}`
      );
      const data = await resp.json();
      if (!resp.ok || !data.ok) {
        showTerminal("❌", "代签链接无效或已过期", data.message || "请确认链接完整，或让好友重新生成代签链接。");
        return false;
      }
      updateCourseHeader(data);
      if (data.status === "signed") {
        showTerminal("✅", "已帮好友签到成功！", data.status_message || "好友已完成签到。");
        return false;
      }
      if (data.status === "expired" || data.status === "cancelled") {
        showTerminal("⌛", "代签链接已结束", data.status_message || "该代签链接已失效。");
        return false;
      }
      if (!wsConnected && data.status_message) {
        setStatus(data.status_message, data.status === "retry" ? "warn" : "ok");
      }
      return true;
    } catch (_) {
      setStatus("网络连接异常，正在自动重连...", "err");
      return true;
    }
  }

  async function decodeCanvas(canvas, fastMode) {
    if (nativeDetector) {
      try {
        const hits = await nativeDetector.detect(canvas);
        if (hits && hits.length > 0 && hits[0].rawValue) {
          return hits[0].rawValue;
        }
      } catch (_) {}
    }
    if (typeof window.jsQR === "function") {
      try {
        const img = offCtx.getImageData(0, 0, canvas.width, canvas.height);
        const res = window.jsQR(img.data, img.width, img.height, {
          inversionAttempts: fastMode ? "dontInvert" : "attemptBoth",
        });
        if (res && res.data) return res.data;
      } catch (_) {}
    }
    return "";
  }

  function stopCamera() {
    if (scanTimer) {
      clearTimeout(scanTimer);
      scanTimer = null;
    }
    if (mediaStream) {
      for (const track of mediaStream.getTracks()) {
        try {
          track.stop();
        } catch (_) {}
      }
      mediaStream = null;
    }
    const v = $("cameraVideo");
    if (v) v.srcObject = null;
    $("cameraOverlay")?.classList.remove("hidden");
    $("btnToggleCamera")?.classList.add("hidden");
  }

  async function startCamera() {
    if (roomClosed) return;
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      $("cameraOverlayText").textContent = "当前浏览器不支持实时相机流，请直接点击下方「拍照 / 相册识别」";
      return;
    }
    stopCamera();
    try {
      mediaStream = await navigator.mediaDevices.getUserMedia({
        audio: false,
        video: {
          facingMode: { ideal: "environment" },
          width: { ideal: 1280 },
          height: { ideal: 720 },
        },
      });
      const v = $("cameraVideo");
      v.srcObject = mediaStream;
      await v.play();
      $("cameraOverlay").classList.add("hidden");
      $("btnToggleCamera").classList.remove("hidden");
      setStatus("后置摄像头已开启，请对准教室二维码", "ok");

      const scanLoop = async () => {
        if (!mediaStream || roomClosed) return;
        if (busyFrame || !v.videoWidth || !v.videoHeight) {
          scanTimer = setTimeout(scanLoop, 80);
          return;
        }
        busyFrame = true;
        try {
          frameCount += 1;
          const maxSide = 960;
          const scale = Math.min(1, maxSide / Math.max(v.videoWidth, v.videoHeight));
          const w = Math.max(1, Math.round(v.videoWidth * scale));
          const h = Math.max(1, Math.round(v.videoHeight * scale));
          if (offCanvas.width !== w || offCanvas.height !== h) {
            offCanvas.width = w;
            offCanvas.height = h;
          }
          offCtx.drawImage(v, 0, 0, w, h);
          const qrText = await decodeCanvas(offCanvas, frameCount % 4 !== 0);
          if (qrText) {
            const enc = extractEnc(qrText);
            if (enc) {
              await submitEnc(enc, false);
            }
          }
        } catch (_) {
        } finally {
          busyFrame = false;
          if (mediaStream && !roomClosed) {
            scanTimer = setTimeout(scanLoop, 80);
          }
        }
      };
      scanTimer = setTimeout(scanLoop, 120);
    } catch (_) {
      $("cameraOverlayText").textContent =
        "未获取到摄像头权限（微信/部分浏览器受限），请直接点击下方「拍照 / 相册识别」完成扫码";
      setStatus("可直接使用下方「拍照 / 相册识别」上传二维码照片", "warn");
    }
  }

  async function handlePhotoFile(file) {
    if (!file || roomClosed) return;
    setStatus("正在识别照片中的二维码...", "warn");
    try {
      const url = URL.createObjectURL(file);
      const img = new Image();
      await new Promise((resolve, reject) => {
        img.onload = resolve;
        img.onerror = reject;
        img.src = url;
      });
      URL.revokeObjectURL(url);
      const maxSide = 1400;
      const scale = Math.min(1, maxSide / Math.max(img.naturalWidth || 1, img.naturalHeight || 1));
      const w = Math.max(1, Math.round((img.naturalWidth || 1) * scale));
      const h = Math.max(1, Math.round((img.naturalHeight || 1) * scale));
      offCanvas.width = w;
      offCanvas.height = h;
      offCtx.drawImage(img, 0, 0, w, h);
      const qrText = await decodeCanvas(offCanvas, false);
      const enc = extractEnc(qrText);
      if (!enc) {
        setStatus(
          qrText ? "已识别二维码，但不是学习通签到二维码" : "未能从照片中识别出二维码，请拍清二维码后重试",
          "err"
        );
        return;
      }
      await submitEnc(enc, true);
    } catch (_) {
      setStatus("照片解析失败，请重新拍照或选择图片", "err");
    }
  }

  $("btnStartCamera")?.addEventListener("click", () => startCamera());
  $("btnToggleCamera")?.addEventListener("click", () => stopCamera());
  $("photoInput")?.addEventListener("change", (e) => {
    const f = e.target.files && e.target.files[0];
    e.target.value = "";
    if (f) handlePhotoFile(f);
  });

  async function boot() {
    if (!roomId || !token) {
      showTerminal("❌", "无效的代签链接", "缺少必要参数，请让好友重新从 XXT助手 中复制完整链接。");
      return;
    }
    const ok = await fetchMetaOnce();
    if (!ok) return;
    startCountdown();
    connectWebSocket();
    metaPollTimer = setInterval(() => {
      if (!roomClosed && !wsConnected) {
        fetchMetaOnce();
      }
    }, 3000);
    startCamera();
  }

  boot();
})();
