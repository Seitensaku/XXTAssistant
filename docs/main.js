const device = recommendedDevice(navigator);
const packages = {
  windows: {name: "Windows x64", alias: "XXTAssistant-Windows.exe"},
  macos: {name: "macOS", alias: "XXTAssistant-macOS.dmg"},
  android: {name: "Android", alias: "XxtAssistant-Android.apk"}
};
let selected = packages[device.os] ? device.os : "windows";
const byId = id => document.getElementById(id);

function updateDownload() {
  const pkg = packages[selected];
  document.querySelector(".hero").dataset.platform = selected;
  byId("direct").href = byId(`${selected}-link`).href;
  byId("direct").setAttribute("aria-label", `立即下载 ${pkg.name} 版`);
  if (device.upcoming) {
    byId("compatibility").hidden = false;
    byId("compatibility").textContent = `${device.name} 版正在全力开发中，当前下载的是 ${pkg.name} 版。`;
  }
  const badge = byId("release");
  badge.hidden = !pkg.version;
  badge.textContent = pkg.version || "";
  badge.parentElement.href = "https://github.com/Seitensaku/XXTAssistant/releases" +
    (pkg.tag ? `/tag/${encodeURIComponent(pkg.tag)}` : "");
}

function switcher(attribute, initial, onChange) {
  const buttons = Array.from(document.querySelectorAll(`[data-${attribute}]`));
  const group = buttons[0]?.parentElement;
  if (group) group.style.setProperty("--count", String(buttons.length));
  function choose(value) {
    let activeIndex = 0;
    buttons.forEach((button, idx) => {
      const matched = button.dataset[attribute] === value;
      button.setAttribute("aria-pressed", matched);
      if (matched) activeIndex = idx;
    });
    if (group) {
      group.style.setProperty("--index", String(activeIndex));
      group.classList.toggle("second", activeIndex === 1 && buttons.length === 2);
    }
    onChange(value);
  }
  buttons.forEach(button => button.addEventListener("click", () => choose(button.dataset[attribute])));
  choose(initial);
}

switcher("os", selected, os => {
  selected = os;
  updateDownload();
});
switcher("engine", "api", group => {
  byId("api").hidden = group !== "api";
  byId("cli").hidden = group !== "cli";
});

fetch("./download/files/versions.json", {cache: "no-store"})
  .then(response => response.ok ? response.json() : null)
  .then(data => {
    if (!data?.files || data.ok === false) return;
    for (const [os, pkg] of Object.entries(packages)) {
      const entry = data.files[pkg.alias];
      if (!entry || typeof entry.filename !== "string" || !entry.filename) continue;
      const link = byId(`${os}-link`);
      link.href = packageUrl(entry.url, link.href);
      pkg.tag = entry.tag;
      const version = entry.version || entry.tag;
      if (version) {
        pkg.version = "v" + String(version).replace(/^v/i, "");
        byId(`${os}-version`).textContent = pkg.version;
      }
    }
    updateDownload();
  })
  .catch(() => { /* Stable package aliases remain usable without the manifest. */ });

const menu = byId("menu");
function showMenu(show) {
  menu.setAttribute("aria-expanded", show);
  byId("navigation").classList.toggle("open", show);
}
document.addEventListener("click", event => {
  showMenu(menu.contains(event.target) && menu.getAttribute("aria-expanded") !== "true");
});
document.addEventListener("keydown", event => {
  if (event.key === "Escape" && menu.getAttribute("aria-expanded") === "true") {
    showMenu(false);
    menu.focus();
  }
});

const reducedMotion = matchMedia("(prefers-reduced-motion: reduce)");

// Reuse the actual engine lists, including the group that is currently hidden.
const track = document.querySelector(".model-track");
document.querySelectorAll(".engines a").forEach(name => {
  const item = document.createElement("div");
  item.textContent = name.textContent;
  track.append(item);
});
const engineCount = track.childElementCount;
track.style.setProperty("--period", `${engineCount * 1.35}s`);
// Slow down near each row's center without stopping between names.
const curve = [0, .055, .14, .28, .5, .72, .86, .945];
const stops = Array.from({length: engineCount}, (_, i) => curve.map(x => (i + x) / engineCount));
track.style.setProperty("--roll", `linear(${stops.flat().join(",")},1)`);
// An identical second copy crosses the viewport as the first one leaves.
track.append(...Array.from(track.children, item => item.cloneNode(true)));

function watchVisibility(element, update) {
  let visible = false;
  const sync = () => update(visible && !document.hidden);
  const observer = new IntersectionObserver(([entry]) => {
    visible = entry.isIntersecting;
    sync();
  });
  observer.observe(element);
  document.addEventListener("visibilitychange", sync);
  reducedMotion.addEventListener("change", sync);
}

document.querySelectorAll(".wheel, .toast, .parcel, .attendance").forEach(element => {
  watchVisibility(element, visible => element.classList.toggle("running", visible && !reducedMotion.matches));
});

const examples = [
  {prompt: "函数 f(x) = x² 的导数是？", options: ["x", "2x", "x²", "2"], correct: 1, reason: "幂函数求导：(x²)′ = 2x。"},
  {prompt: "数列 2、5、8、11 的下一项是？", options: ["12", "13", "14", "15"], correct: 2, reason: "公差为 3，下一项是 11 + 3 = 14。"},
  {prompt: "函数 y = sin x 的最小正周期是？", options: ["2π", "π", "π / 2", "4π"], correct: 0, reason: "正弦曲线每隔 2π 重复一次。"}
];
let currentExample;
function showPractice(progress, cycle) {
  const example = examples[cycle % examples.length];
  if (example !== currentExample) {
    currentExample = example;
    byId("question-number").textContent = `0${cycle % examples.length + 1} / 0${examples.length}`;
    byId("prompt").textContent = example.prompt;
    byId("answers").replaceChildren(...example.options.map((value, index) => {
      const item = document.createElement("li");
      item.textContent = value;
      if (index === example.correct) {
        item.className = "chosen";
        item.append(document.querySelector(".wheel svg").cloneNode(true));
      }
      return item;
    }));
  }
  const message = progress < .2 ? "正在识别题目…" : progress < .52 ? "正在分析选项…" : example.reason;
  if (byId("phase").textContent !== message) byId("phase").textContent = message;
}

function showIsland(progress) {
  // Start the next task while both percentages are hidden behind the completion message.
  const compact = progress >= .95 ? 68 : 68 + Math.min(4, Math.floor(progress * 20));
  const mini = byId("mini-percent");
  if (mini.textContent !== `${compact}%`) {
    mini.textContent = `${compact}%`;
    if (progress < .24 && !reducedMotion.matches) {
      mini.animate([{transform: "translateY(3px)", opacity: .45}, {transform: "none", opacity: 1}], 160);
    }
  }
  const fraction = Math.min(1, Math.max(0, (progress - .34) / .32));
  const value = 72 + Math.round(28 * fraction);
  if (byId("percent").textContent !== `${value}%`) {
    byId("percent").textContent = `${value}%`;
    byId("island").style.setProperty("--progress", value / 100);
  }
}

// Read the CSS timeline so offscreen pauses cannot desync the text.
function setupDemo(id, timeline, render) {
  const demo = byId(id);
  const clock = demo.querySelector(timeline);
  let frame;
  render(0, 0);
  watchVisibility(demo, visible => {
    cancelAnimationFrame(frame);
    const playing = visible && !reducedMotion.matches;
    demo.classList.toggle("running", playing);
    if (reducedMotion.matches) render(.6, 0);
    if (!playing) return;
    const animation = clock.getAnimations()[0];
    if (!animation) {
      render(.6, 0);
      return;
    }
    function update() {
      const {progress, currentIteration} = animation.effect.getComputedTiming();
      render(progress ?? 0, currentIteration ?? 0);
      frame = requestAnimationFrame(update);
    }
    update();
  });
}
setupDemo("practice", ".question", showPractice);
setupDemo("island", ".capsule", showIsland);

const methods = Array.from(document.querySelectorAll(".kinds span"), item => item.textContent);
let method = 0;
document.querySelector(".kinds").addEventListener("animationiteration", () => {
  method = (method + 1) % methods.length;
  const name = methods[method];
  byId("sign-type").textContent = name === "签到码" ? name : `${name}签到`;
});

const questions = document.querySelectorAll(".question-toggle");
questions.forEach(button => button.addEventListener("click", () => {
  for (const question of questions) {
    const expand = question === button && question.getAttribute("aria-expanded") !== "true";
    question.setAttribute("aria-expanded", expand);
    byId(question.getAttribute("aria-controls")).toggleAttribute("inert", !expand);
  }
}));

function countPackageSize() {
  const amount = byId("megabytes");
  const start = performance.now();
  function count(now) {
    const progress = Math.min(1, Math.max(0, (now - start) / 850));
    amount.textContent = Math.round(50 * (1 - (1 - progress) ** 3));
    if (progress < 1) requestAnimationFrame(count);
  }
  requestAnimationFrame(count);
}

if (!reducedMotion.matches) {
  const observer = new IntersectionObserver(entries => {
    for (const entry of entries) {
      if (entry.isIntersecting) {
        if (entry.target.id === "megabytes") countPackageSize();
        else entry.target.classList.add("arrive");
        observer.unobserve(entry.target);
      }
    }
  });
  document.querySelectorAll(".block h2, article, .steps li, #megabytes").forEach(el => observer.observe(el));
}
