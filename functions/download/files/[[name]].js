/**
 * Cloudflare Pages Function: streaming reverse proxy for GitHub Releases assets.
 *
 * Routes:
 *   GET /download/files/<filename>         -> latest GitHub Release asset
 *   GET /download/files/<tag>/<filename>   -> specific GitHub Release tag asset
 *   GET /download/files/versions.json      -> latest release metadata per asset
 *   GET /download/files/                   -> 302 redirect to /download/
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

async function fetchRecentReleases() {
  const apiUrl = `https://api.github.com/repos/${GITHUB_OWNER}/${GITHUB_REPO}/releases?per_page=20`;
  const cacheKey = new Request(apiUrl, { method: "GET" });
  const edgeCache = typeof caches !== "undefined" && caches.default ? caches.default : null;

  let releases = null;
  if (edgeCache) {
    try {
      const cached = await edgeCache.match(cacheKey);
      if (cached && cached.ok) {
        releases = await cached.json();
      }
    } catch (_) {
      releases = null;
    }
  }

  if (!Array.isArray(releases)) {
    const apiResp = await fetch(apiUrl, {
      method: "GET",
      headers: {
        "User-Agent": "XxtAssistant-DownloadProxy/1.0",
        Accept: "application/vnd.github+json",
      },
    });
    if (!apiResp.ok) return null;
    const text = await apiResp.text();
    try {
      releases = JSON.parse(text);
    } catch (_) {
      return null;
    }
    if (edgeCache && Array.isArray(releases)) {
      try {
        await edgeCache.put(
          cacheKey,
          new Response(text, {
            status: 200,
            headers: {
              "Content-Type": "application/json; charset=utf-8",
              "Cache-Control": "public, max-age=300",
            },
          }),
        );
      } catch (_) {}
    }
  }

  return Array.isArray(releases) ? releases : null;
}

const ASSET_ALIAS_PATTERNS = {
  "XxtAssistant-Android.apk": /^(?:aaa)?xxtassistant[_-]v?[\d.]+[_-]android\.apk$/i,
  "XXTAssistant-Windows.exe": /^xxtassistant[_-]v?[\d.]+[_-]x64[_-](?:windows|installer)\.exe$/i,
};

function findAliasRegex(filename) {
  const lower = String(filename || "").toLowerCase();
  for (const [aliasKey, regex] of Object.entries(ASSET_ALIAS_PATTERNS)) {
    if (aliasKey.toLowerCase() === lower) {
      return regex;
    }
  }
  return null;
}

function matchAssetForRequest(assets, filename) {
  if (!Array.isArray(assets)) return null;
  const exact = assets.find((a) => a && a.name === filename && a.browser_download_url);
  if (exact) return exact;
  const aliasRegex = findAliasRegex(filename);
  if (!aliasRegex) return null;
  return assets.find((a) => a && a.name && aliasRegex.test(String(a.name)) && a.browser_download_url) || null;
}

async function resolveFallbackAsset(filename) {
  const releases = await fetchRecentReleases();
  if (!Array.isArray(releases)) return null;
  for (const rel of releases) {
    if (!rel || rel.draft || rel.prerelease || !Array.isArray(rel.assets)) continue;
    const match = matchAssetForRequest(rel.assets, filename);
    if (match) {
      return {
        url: String(match.browser_download_url),
        name: String(match.name),
      };
    }
  }
  return null;
}

async function handleVersionsJson(request) {
  let releases;
  try {
    releases = await fetchRecentReleases();
  } catch (err) {
    return new Response(
      JSON.stringify({ ok: false, error: `Failed to fetch releases: ${err && err.message ? err.message : err}` }),
      {
        status: 502,
        headers: {
          "Content-Type": "application/json; charset=utf-8",
          "Access-Control-Allow-Origin": "*",
          "X-Content-Type-Options": "nosniff",
        },
      },
    );
  }
  if (!Array.isArray(releases)) {
    return new Response(JSON.stringify({ ok: false, error: "Failed to fetch releases" }), {
      status: 502,
      headers: {
        "Content-Type": "application/json; charset=utf-8",
        "Access-Control-Allow-Origin": "*",
        "X-Content-Type-Options": "nosniff",
      },
    });
  }

  let latestTag = "";
  let latestVersion = "";
  const files = {};

  for (const rel of releases) {
    if (!rel || rel.draft || rel.prerelease) continue;
    const tag = String(rel.tag_name || "");
    const ver = tag.replace(/^v/i, "");
    if (!latestTag && tag) {
      latestTag = tag;
      latestVersion = ver;
    }
    if (!Array.isArray(rel.assets)) continue;
    for (const asset of rel.assets) {
      if (!asset || !asset.name) continue;
      const urlPath = tag
        ? `/download/files/${encodeURIComponent(tag)}/${encodeURIComponent(asset.name)}`
        : `/download/files/${encodeURIComponent(asset.name)}`;
      const entry = {
        filename: String(asset.name),
        tag,
        version: ver,
        updated_at: asset.updated_at || rel.published_at || "",
        size: Number(asset.size || 0),
        url: new URL(urlPath, request.url).toString(),
      };
      if (!Object.prototype.hasOwnProperty.call(files, asset.name)) {
        files[asset.name] = entry;
      }
      for (const [aliasKey, regex] of Object.entries(ASSET_ALIAS_PATTERNS)) {
        if (!Object.prototype.hasOwnProperty.call(files, aliasKey) && regex.test(String(asset.name))) {
          files[aliasKey] = entry;
        }
      }
    }
  }

  const body = JSON.stringify({
    ok: true,
    latest_tag: latestTag,
    latest_version: latestVersion,
    files,
  });

  return new Response(request.method === "HEAD" ? null : body, {
    status: 200,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store, no-cache, must-revalidate, max-age=0",
      "CDN-Cache-Control": "public, max-age=60",
      Pragma: "no-cache",
      "Access-Control-Allow-Origin": "*",
      "X-Content-Type-Options": "nosniff",
    },
  });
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

  // Redirect /download/files/ to /download/
  if (segments.length === 0) {
    return Response.redirect(new URL("/download/", request.url).toString(), 302);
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
  if (decoded.length === 1 && filename.toLowerCase() === "versions.json") {
    return handleVersionsJson(request);
  }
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

  let upstreamResp = null;
  let downloadName = filename;
  try {
    const isSingleAlias = decoded.length === 1 && findAliasRegex(filename) !== null;
    if (isSingleAlias) {
      const resolved = await resolveFallbackAsset(filename);
      if (resolved) {
        downloadName = resolved.name;
        upstreamResp = await fetch(resolved.url, {
          method: request.method,
          headers: upstreamHeaders,
          redirect: "follow",
        });
      }
    }

    if (!upstreamResp) {
      upstreamResp = await fetch(upstreamUrl, {
        method: request.method,
        headers: upstreamHeaders,
        redirect: "follow",
      });
    }

    // If the latest release didn't re-upload unchanged assets (e.g. plugins), fall back to the
    // most recent formal release that contains this exact filename or matching alias.
    if (upstreamResp.status === 404 && decoded.length === 1) {
      const fallback = await resolveFallbackAsset(filename);
      if (fallback) {
        downloadName = fallback.name;
        upstreamResp = await fetch(fallback.url, {
          method: request.method,
          headers: upstreamHeaders,
          redirect: "follow",
        });
      }
    }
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
      `attachment; filename*=UTF-8''${encodeURIComponent(downloadName)}`,
    );
  }
  respHeaders.set("Accept-Ranges", "bytes");
  if (decoded.length === 2) {
    respHeaders.set("Cache-Control", "public, max-age=3600");
  } else {
    // Mutable single-segment "latest" URLs must not be cached by Cloudflare's 4h browser TTL floor or browsers.
    respHeaders.set("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0");
    respHeaders.set("CDN-Cache-Control", "no-store");
    respHeaders.set("Pragma", "no-cache");
  }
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
