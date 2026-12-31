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

function extractSemverFromText(text) {
  const m = String(text || "").match(/(\d+\.\d+(?:\.\d+)?)/);
  return m ? m[1] : "";
}

function extractReleaseVersion(rel) {
  if (!rel) return "";
  const fromTag = extractSemverFromText(rel.tag_name);
  if (fromTag) return fromTag;
  const fromName = extractSemverFromText(rel.name);
  if (fromName) return fromName;
  if (Array.isArray(rel.assets)) {
    for (const a of rel.assets) {
      const fromAsset = extractSemverFromText(a && a.name);
      if (fromAsset) return fromAsset;
    }
  }
  return String(rel.tag_name || "").replace(/^v/i, "");
}

function compareSemver(a, b) {
  const isSemver = (v) => /^\d+\.\d+(?:\.\d+)?$/.test(String(v || ""));
  const aValid = isSemver(a);
  const bValid = isSemver(b);
  if (aValid && !bValid) return 1;
  if (!aValid && bValid) return -1;
  if (!aValid && !bValid) return String(a || "").localeCompare(String(b || ""));
  const ap = String(a).split(".").map((n) => parseInt(n, 10) || 0);
  const bp = String(b).split(".").map((n) => parseInt(n, 10) || 0);
  const len = Math.max(ap.length, bp.length);
  for (let i = 0; i < len; i++) {
    const av = ap[i] || 0;
    const bv = bp[i] || 0;
    if (av !== bv) return av > bv ? 1 : -1;
  }
  return 0;
}

function sortFormalReleases(releases) {
  return (Array.isArray(releases) ? releases : [])
    .filter((rel) => rel && !rel.draft && !rel.prerelease)
    .slice()
    .sort((a, b) => {
      const cmp = compareSemver(extractReleaseVersion(b), extractReleaseVersion(a));
      if (cmp !== 0) return cmp;
      const tb = Date.parse(b.published_at || b.created_at || "") || 0;
      const ta = Date.parse(a.published_at || a.created_at || "") || 0;
      return tb - ta;
    });
}

function decodeXmlEntities(str) {
  return String(str || "")
    .replace(/&#x([0-9a-f]+);/gi, (_, hex) => {
      const code = parseInt(hex, 16);
      return code >= 0 && code <= 0x10ffff ? String.fromCodePoint(code) : "";
    })
    .replace(/&#(\d+);/g, (_, dec) => {
      const code = parseInt(dec, 10);
      return code >= 0 && code <= 0x10ffff ? String.fromCodePoint(code) : "";
    })
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&apos;/g, "'")
    .replace(/&nbsp;/g, " ")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&amp;/g, "&");
}

function extractReleaseSummary(body) {
  const lines = String(body || "").split(/\r?\n/);
  const summaryRe =
    /^\s*(?:[-*>]+\s*)?(?:\*\*|__)?summary(?:\*\*|__)?\s*[:：]\s*(?:\*\*|__)?\s*(.+?)(?:\*\*|__)?\s*$/i;
  let summary = "";
  for (const line of lines) {
    const match = line.match(summaryRe);
    if (match) {
      summary = String(match[1] || "").trim();
    }
  }
  return summary.length > 200 ? summary.slice(0, 200) : summary;
}

async function fetchRecentReleasesFromWeb() {
  const baseRepoUrl = `https://github.com/${GITHUB_OWNER}/${GITHUB_REPO}`;
  const webHeaders = { "User-Agent": "XxtAssistant-DownloadProxy/1.0" };
  const descriptors = new Map();

  // 1) Resolve /releases/latest redirect to always include the latest tag
  try {
    const latestResp = await fetch(`${baseRepoUrl}/releases/latest`, {
      method: "GET",
      headers: webHeaders,
      redirect: "manual",
    });
    const loc = latestResp.headers.get("location") || "";
    const m = loc.match(/\/releases\/tag\/([^/?#]+)/i);
    if (m) {
      const tag = decodeURIComponent(m[1]);
      descriptors.set(tag, { tag, name: tag, updated: "", body: "" });
    }
  } catch (_) {}

  // 2) Parse releases.atom for recent tags, titles, and timestamps (no API rate limit)
  try {
    const atomResp = await fetch(`${baseRepoUrl}/releases.atom`, {
      method: "GET",
      headers: webHeaders,
    });
    if (atomResp.ok) {
      const xml = await atomResp.text();
      const entryRe = /<entry>([\s\S]*?)<\/entry>/gi;
      const entries = [];
      let em;
      while ((em = entryRe.exec(xml)) !== null) {
        const block = em[1];
        const linkMatch = block.match(/\/releases\/tag\/([^"'/?#\s]+)/i);
        if (!linkMatch) continue;
        const tag = decodeURIComponent(linkMatch[1]);
        const titleMatch = block.match(/<title[^>]*>([\s\S]*?)<\/title>/i);
        const updMatch = block.match(/<updated[^>]*>([\s\S]*?)<\/updated>/i);
        const contentMatch = block.match(/<content[^>]*>([\s\S]*?)<\/content>/i);
        let bodyText = "";
        if (contentMatch) {
          bodyText = decodeXmlEntities(contentMatch[1])
            .replace(/<br\b[^>]*>/gi, "\n")
            .replace(/<\/(?:p|div|li)\s*>/gi, "\n")
            .replace(/<[^>]*>/g, "")
            .trim();
        }
        entries.push({
          tag,
          name: titleMatch ? decodeXmlEntities(titleMatch[1].trim()) : tag,
          updated: updMatch ? updMatch[1].trim() : "",
          body: bodyText,
        });
      }
      entries.sort((a, b) => (Date.parse(b.updated || "") || 0) - (Date.parse(a.updated || "") || 0));
      for (const e of entries) {
        const existing = descriptors.get(e.tag);
        if (!existing) {
          descriptors.set(e.tag, e);
        } else {
          if (e.name && existing.name === existing.tag) existing.name = e.name;
          if (e.updated && !existing.updated) existing.updated = e.updated;
          if (e.body && !existing.body) existing.body = e.body;
        }
      }
    }
  } catch (_) {}

  const selected = Array.from(descriptors.values()).slice(0, 5);
  if (selected.length === 0) return null;

  const dlPrefix = `/${GITHUB_OWNER}/${GITHUB_REPO}/releases/download/`.toLowerCase();
  const resolved = await Promise.all(
    selected.map(async (desc) => {
      try {
        const expResp = await fetch(
          `${baseRepoUrl}/releases/expanded_assets/${encodeURIComponent(desc.tag)}`,
          { method: "GET", headers: webHeaders },
        );
        if (!expResp.ok) return null;
        const html = await expResp.text();
        const assets = [];
        const seen = new Set();
        const liRe = /<li[\s\S]*?<\/li>/gi;
        let lm;
        while ((lm = liRe.exec(html)) !== null) {
          const li = lm[0];
          const hrefMatch = li.match(/href="([^"]*\/releases\/download\/[^"]+)"/i);
          if (!hrefMatch) continue;
          const href = decodeXmlEntities(hrefMatch[1]);
          if (!href.toLowerCase().includes(dlPrefix)) continue;
          const parts = href.split("/");
          const rawName = parts[parts.length - 1].split("?")[0];
          if (!rawName) continue;
          let assetName;
          try {
            assetName = decodeURIComponent(rawName);
          } catch (_) {
            assetName = rawName;
          }
          if (seen.has(assetName)) continue;
          seen.add(assetName);
          const timeMatch = li.match(/datetime="([^"]+)"/i);
          assets.push({
            name: assetName,
            updated_at: timeMatch ? timeMatch[1] : desc.updated || "",
            size: 0,
            browser_download_url: href.startsWith("http") ? href : `https://github.com${href}`,
          });
        }
        return {
          tag_name: desc.tag,
          name: desc.name || desc.tag,
          body: desc.body || "",
          draft: false,
          prerelease: false,
          published_at: desc.updated || "",
          assets,
        };
      } catch (_) {
        return null;
      }
    }),
  );

  const list = resolved.filter((r) => r && Array.isArray(r.assets) && r.assets.length > 0);
  return list.length > 0 ? list : null;
}

async function fetchRecentReleases(env) {
  const apiUrl = `https://api.github.com/repos/${GITHUB_OWNER}/${GITHUB_REPO}/releases?per_page=20`;
  const cacheKey = new Request(`https://cache.local/${GITHUB_OWNER}/${GITHUB_REPO}/releases.json`, {
    method: "GET",
  });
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
    const apiHeaders = {
      "User-Agent": "XxtAssistant-DownloadProxy/1.0",
      Accept: "application/vnd.github+json",
    };
    const token = env && env.GITHUB_TOKEN ? String(env.GITHUB_TOKEN).trim() : "";
    if (token) {
      apiHeaders.Authorization = `Bearer ${token}`;
    }

    try {
      const apiResp = await fetch(apiUrl, { method: "GET", headers: apiHeaders });
      if (apiResp.ok) {
        const parsed = await apiResp.json();
        if (Array.isArray(parsed)) {
          releases = parsed;
        }
      }
    } catch (_) {
      releases = null;
    }

    if (!Array.isArray(releases) || releases.length === 0) {
      releases = await fetchRecentReleasesFromWeb();
    }

    if (edgeCache && Array.isArray(releases) && releases.length > 0) {
      try {
        await edgeCache.put(
          cacheKey,
          new Response(JSON.stringify(releases), {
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
  "XXTAssistant-macOS.dmg": /^xxtassistant[_-]v?[\d.]+[_-](?:arm64|universal|x64)[_-]macos\.dmg$/i,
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

async function resolveFallbackAsset(filename, env) {
  const releases = sortFormalReleases(await fetchRecentReleases(env));
  for (const rel of releases) {
    if (!Array.isArray(rel.assets)) continue;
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

async function handleVersionsJson(request, env) {
  let releases;
  try {
    releases = await fetchRecentReleases(env);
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
  let latestSummary = "";
  let latestSummaryCaptured = false;
  const files = {};

  for (const rel of sortFormalReleases(releases)) {
    const tag = String(rel.tag_name || "");
    const ver = extractReleaseVersion(rel);
    if (!latestSummaryCaptured) {
      latestSummary = extractReleaseSummary(rel.body);
      latestSummaryCaptured = true;
    }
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
    latest_summary: latestSummary,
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
  const { request, params, env } = context;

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
    return handleVersionsJson(request, env);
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
      const resolved = await resolveFallbackAsset(filename, env);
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
      const fallback = await resolveFallbackAsset(filename, env);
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
