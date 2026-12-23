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
    if (picker) picker.sync(preference);
  }

  // Custom menu replacing the native <select>; mirrors a menu button for keyboard users.
  function bindPicker() {
    const root = document.querySelector(".theme");
    const trigger = root && root.querySelector(".theme-button");
    const menu = root && root.querySelector(".theme-menu");
    if (!trigger || !menu) return;
    const items = [...menu.querySelectorAll("[role=menuitemradio]")];
    let open = false;

    picker = {
      setOpen(next, moveFocus = false) {
        open = next;
        menu.classList.toggle("open", open);
        trigger.setAttribute("aria-expanded", String(open));
        if (!moveFocus) return;
        if (open) {
          (items.find(item => item.getAttribute("aria-checked") === "true") || items[0]).focus();
        } else {
          trigger.focus();
        }
      },
      sync(value) {
        items.forEach(item => item.setAttribute("aria-checked", String(item.dataset.value === value)));
        const current = items.find(item => item.dataset.value === value);
        trigger.title = `外观：${current ? current.textContent.trim() : "跟随系统"}`;
      }
    };

    trigger.addEventListener("click", event => picker.setOpen(!open, event.detail === 0));
    items.forEach(item => item.addEventListener("click", () => {
      apply(item.dataset.value);
      try { localStorage.setItem(key, preference); } catch {}
      picker.setOpen(false, true);
    }));
    document.addEventListener("click", event => {
      if (open && !root.contains(event.target)) picker.setOpen(false);
    });
    root.addEventListener("keydown", event => {
      const index = items.indexOf(document.activeElement);
      if (event.key === "Escape") {
        if (open) picker.setOpen(false, true);
      } else if (event.key === "ArrowDown" || event.key === "ArrowUp") {
        event.preventDefault();
        if (!open) {
          picker.setOpen(true, true);
          return;
        }
        const step = event.key === "ArrowDown" ? 1 : -1;
        const next = index < 0 ? items.findIndex(item => item.getAttribute("aria-checked") === "true")
          : (index + step + items.length) % items.length;
        items[next < 0 ? (step > 0 ? 0 : items.length - 1) : next].focus();
      } else if (event.key === "Home" || event.key === "End") {
        if (index < 0) return;
        event.preventDefault();
        (event.key === "Home" ? items[0] : items[items.length - 1]).focus();
      } else if (event.key === "Tab") {
        picker.setOpen(false);
      }
    });
  }

  try { preference = localStorage.getItem(key); } catch {}
  apply(preference);
  system.addEventListener("change", () => apply(preference));
  window.addEventListener("storage", event => {
    if (event.key === key || event.key === null) apply(event.newValue);
  });
  document.addEventListener("DOMContentLoaded", () => {
    bindPicker();
    apply(preference);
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
