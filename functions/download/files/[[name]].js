/**
 * Cloudflare Pages Function: streaming reverse proxy for GitHub Releases assets.
 *
 * Routes:
 *   GET /download/files/<filename>         -> latest GitHub Release asset
 *   GET /download/files/<tag>/<filename>   -> specific GitHub Release tag asset
 *   GET /download/files/                   -> falls through to docs/download/files/index.html
 *
 * Repository: https://github.com/Seitensaku/XXTAssistant
 */

const GITHUB_OWNER = "Seitensaku";
const GITHUB_REPO = "XXTAssistant";

const ALLOWED_EXTENSIONS = [
  ".apk",
  ".exe",
  ".msi",
  ".zip",
  ".dmg",
  ".tar.gz",
  ".json",
  ".txt",
  ".sha256",
];

const MIME_BY_EXT = {
  ".apk": "application/vnd.android.package-archive",
  ".exe": "application/vnd.microsoft.portable-executable",
  ".msi": "application/x-msi",
  ".zip": "application/zip",
  ".dmg": "application/x-apple-diskimage",
  ".tar.gz": "application/gzip",
  ".json": "application/json; charset=utf-8",
  ".txt": "text/plain; charset=utf-8",
  ".sha256": "text/plain; charset=utf-8",
};

function isSafeSegment(seg) {
  if (!seg || seg.length > 200) return false;
  if (seg === "." || seg === ".." || seg.includes("/") || seg.includes("\\") || seg.includes("\0")) {
    return false;
  }
  return true;
}

function getAllowedExtension(filename) {
  const lower = filename.toLowerCase();
  for (const ext of ALLOWED_EXTENSIONS) {
    if (lower.endsWith(ext)) return ext;
  }
  return "";
}

function buildUpstreamUrl(segments) {
  if (segments.length === 1) {
    const filename = segments[0];
    return `https://github.com/${GITHUB_OWNER}/${GITHUB_REPO}/releases/latest/download/${encodeURIComponent(filename)}`;
  }
  if (segments.length === 2) {
    const [tag, filename] = segments;
    return `https://github.com/${GITHUB_OWNER}/${GITHUB_REPO}/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(filename)}`;
  }
  return "";
}

export async function onRequest(context) {
  const { request, params } = context;

  if (request.method !== "GET" && request.method !== "HEAD") {
    return new Response("Method Not Allowed", {
      status: 405,
      headers: { Allow: "GET, HEAD" },
    });
  }

  const rawParam = params && params.name;
  const segments = Array.isArray(rawParam)
    ? rawParam.filter(Boolean)
    : rawParam
      ? [String(rawParam)]
      : [];

  // Let /download/files/ serve docs/download/files/index.html
  if (segments.length === 0) {
    return context.next();
  }

  if (segments.length > 2) {
    return new Response("Not Found", { status: 404 });
  }

  const decoded = [];
  for (const s of segments) {
    let dec;
    try {
      dec = decodeURIComponent(s);
    } catch (_) {
      return new Response("Bad Request", { status: 400 });
    }
    if (!isSafeSegment(dec)) {
      return new Response("Bad Request", { status: 400 });
    }
    decoded.push(dec);
  }

  const filename = decoded[decoded.length - 1];
  const ext = getAllowedExtension(filename);
  if (!ext) {
    // Allow static assets inside docs/download/files/ (e.g. index.html, css) to fall through
    if (filename.toLowerCase().endsWith(".html") || filename.toLowerCase().endsWith(".css")) {
      return context.next();
    }
    return new Response("Unsupported file type", { status: 403 });
  }

  const upstreamUrl = buildUpstreamUrl(decoded);
  const upstreamHeaders = new Headers({
    "User-Agent": "XxtAssistant-DownloadProxy/1.0",
  });
  for (const h of ["Range", "If-None-Match", "If-Modified-Since"]) {
    const val = request.headers.get(h);
    if (val) upstreamHeaders.set(h, val);
  }

  let upstreamResp;
  try {
    upstreamResp = await fetch(upstreamUrl, {
      method: request.method,
      headers: upstreamHeaders,
      redirect: "follow",
    });
  } catch (err) {
    return new Response(`Upstream fetch failed: ${err && err.message ? err.message : err}`, {
      status: 502,
      headers: { "Content-Type": "text/plain; charset=utf-8" },
    });
  }

  if (upstreamResp.status === 404) {
    return new Response(
      `文件暂未上传到 GitHub Releases：${filename}\n请确认已在 https://github.com/${GITHUB_OWNER}/${GITHUB_REPO}/releases 发布对应附件。`,
      {
        status: 404,
        headers: { "Content-Type": "text/plain; charset=utf-8" },
      },
    );
  }

  const respHeaders = new Headers();
  respHeaders.set("Content-Type", MIME_BY_EXT[ext] || "application/octet-stream");
  if (ext !== ".json" && ext !== ".txt") {
    respHeaders.set(
      "Content-Disposition",
      `attachment; filename*=UTF-8''${encodeURIComponent(filename)}`,
    );
  }
  respHeaders.set("Accept-Ranges", "bytes");
  respHeaders.set("Cache-Control", "public, max-age=300");
  respHeaders.set("X-Content-Type-Options", "nosniff");

  for (const h of ["Content-Length", "Content-Range", "ETag", "Last-Modified"]) {
    const val = upstreamResp.headers.get(h);
    if (val) respHeaders.set(h, val);
  }

  return new Response(request.method === "HEAD" ? null : upstreamResp.body, {
    status: upstreamResp.status,
    headers: respHeaders,
  });
}
