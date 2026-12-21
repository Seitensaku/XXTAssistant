// Apply the saved appearance before either page paints.
(() => {
  const system = matchMedia("(prefers-color-scheme: dark)");
  const key = "xxt-appearance";
  let preference = "auto";
  let picker;

  function apply(value) {
    preference = ["light", "dark"].includes(value) ? value : "auto";
    document.documentElement.dataset.theme = preference === "auto"
      ? (system.matches ? "dark" : "light") : preference;
    if (picker) {
      picker.value = preference;
      picker.title = `外观：${picker.selectedOptions[0].textContent}`;
    }
  }

  try { preference = localStorage.getItem(key); } catch {}
  apply(preference);
  system.addEventListener("change", () => apply(preference));
  window.addEventListener("storage", event => {
    if (event.key === key || event.key === null) apply(event.newValue);
  });
  document.addEventListener("DOMContentLoaded", () => {
    picker = document.querySelector(".theme select");
    apply(preference);
    picker.addEventListener("change", () => {
      apply(picker.value);
      try { localStorage.setItem(key, preference); } catch {}
    });
  });
})();

function recommendedDevice({userAgent, platform, maxTouchPoints}) {
  const ipad = /Macintosh|MacIntel/i.test(`${userAgent} ${platform}`) && maxTouchPoints > 1;
  if (ipad || /iPhone|iPad|iPod/i.test(userAgent)) return {os: "android", name: "iOS", upcoming: true};
  if (/Android/i.test(userAgent)) return {os: "android", name: "Android"};
  if (/Mac/i.test(`${userAgent} ${platform}`)) return {os: "windows", name: "macOS", upcoming: true};
  const windows = /Windows/i.test(userAgent) || /^Win/i.test(platform);
  return {os: "windows", name: windows ? "Windows" : ""};
}

function packageUrl(url, fallback) {
  if (typeof url !== "string" || !url) return fallback;
  try {
    const target = new URL(url, location.href);
    const trusted = target.origin === location.origin || target.origin === "https://xxt.reistone.top";
    if (trusted && /^https?:$/.test(target.protocol) && target.pathname.includes("/download/files/")) {
      return target.href;
    }
  } catch {}
  return fallback;
}
