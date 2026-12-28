// Feature-detect native Popover API and load polyfill only if missing
if (!Object.hasOwn(HTMLElement.prototype, "popover")) {
  import("https://unpkg.com/@oddbird/popover-polyfill@latest/dist/popover.min.js").catch(() => {});
}

// Responsive Navbar: measure whether inline row fits without wrapping
(function initNavbar() {
  const header = document.querySelector(".site-header");
  const inner = header?.querySelector(".header-inner");
  const menu = document.getElementById("site-menu");
  if (!header || !inner || !menu) return;

  let lastCollapsedWidth = 0;

  function updateLayout() {
    const wasWide = header.classList.contains("is-wide");
    const currentWidth = header.clientWidth;

    if (!wasWide && currentWidth <= lastCollapsedWidth) {
      return;
    }

    const wasOpen = !wasWide && menu.matches(":popover-open, .\\:popover-open");
    header.classList.add("is-measuring", "is-wide");
    menu.removeAttribute("popover");

    const fits = inner.scrollWidth <= inner.clientWidth;

    if (fits) {
      lastCollapsedWidth = 0;
    } else {
      header.classList.remove("is-wide");
      menu.setAttribute("popover", "auto");
      lastCollapsedWidth = currentWidth;
      if (wasOpen && typeof menu.showPopover === "function") {
        try {
          menu.showPopover();
        } catch (_) {}
      }
    }

    requestAnimationFrame(() => header.classList.remove("is-measuring"));
  }

  const ro = new ResizeObserver(updateLayout);
  ro.observe(header);
  ro.observe(menu);
  updateLayout();
})();

// Two-state color-scheme toggle (System default vs explicit opposite)
(function initThemeToggle() {
  const btn = document.getElementById("theme-toggle");
  const meta = document.querySelector('meta[name="color-scheme"]');
  if (!btn || !meta) return;

  const mq = window.matchMedia("(prefers-color-scheme: dark)");

  function getStored() {
    try {
      return localStorage.getItem("color-scheme");
    } catch (_) {
      return null;
    }
  }

  function setStored(val) {
    try {
      if (val) localStorage.setItem("color-scheme", val);
      else localStorage.removeItem("color-scheme");
    } catch (_) {}
  }

  function currentRendered() {
    const stored = getStored();
    if (stored === "light" || stored === "dark") return stored;
    return mq.matches ? "dark" : "light";
  }

  btn.addEventListener("click", () => {
    const target = currentRendered() === "dark" ? "light" : "dark";
    const system = mq.matches ? "dark" : "light";
    if (target === system) {
      setStored(null);
      meta.content = "light dark";
    } else {
      setStored(target);
      meta.content = target;
    }
  });

  window.addEventListener("storage", (e) => {
    if (e.key === "color-scheme") {
      meta.content = e.newValue ?? "light dark";
    }
  });
})();

// Prevent double-submit on publish form while keeping native validation
(function initPublishForm() {
  const form = document.getElementById("publish-form");
  const submitBtn = document.getElementById("publish-submit");
  if (!form || !submitBtn) return;

  form.addEventListener("submit", () => {
    if (form.checkValidity()) {
      submitBtn.disabled = true;
      submitBtn.textContent = "Publishing...";
    }
  });
})();

// Copy buttons (/create prompt and / installer command)
(function initCopyButtons() {
  document.querySelectorAll("[data-copy-target]").forEach((btn) => {
    const targetId = btn.getAttribute("data-copy-target");
    const source = targetId ? document.getElementById(targetId) : null;
    const statusId = btn.getAttribute("data-status-target");
    const status = statusId ? document.getElementById(statusId) : null;
    if (!source) return;

    btn.addEventListener("click", async () => {
      const text = source.textContent ?? "";
      const doneLabel = btn.dataset.copiedLabel || "Copied!";
      const origLabel = btn.dataset.defaultLabel || btn.textContent;
      try {
        await navigator.clipboard.writeText(text);
      } catch (_) {
        const range = document.createRange();
        range.selectNodeContents(source);
        const sel = window.getSelection();
        sel?.removeAllRanges();
        sel?.addRange(range);
      }
      btn.textContent = doneLabel;
      if (status) status.textContent = doneLabel;
      setTimeout(() => {
        btn.textContent = origLabel;
        if (status) status.textContent = "";
      }, 2200);
    });
  });
})();

// OS detection & installer tabs on Home
(function initInstallerTabs() {
  const tabs = Array.from(document.querySelectorAll('[role="tab"][data-os]'));
  if (tabs.length === 0) return;

  const heroCta = document.getElementById("hero-install-cta");
  const osHint = document.getElementById("hero-os-hint");

  function syncHeroOs(os) {
    if (!heroCta || !osHint) return;
    if (os !== "windows" && os !== "unix") return;
    const isWin = os === "windows";
    heroCta.textContent = isWin ? heroCta.dataset.winLabel : heroCta.dataset.unixLabel;
    osHint.textContent = isWin ? osHint.dataset.winHint : osHint.dataset.unixHint;
  }

  function activate(os) {
    tabs.forEach((tab) => {
      const active = tab.dataset.os === os;
      tab.setAttribute("aria-selected", active ? "true" : "false");
      const panelId = tab.getAttribute("aria-controls");
      const panel = panelId ? document.getElementById(panelId) : null;
      if (panel) panel.hidden = !active;
    });
    syncHeroOs(os);
  }

  tabs.forEach((tab) => {
    tab.addEventListener("click", () => activate(tab.dataset.os));
  });

  const ua = navigator.userAgent.toLowerCase();
  const detected = ua.includes("win") ? "windows" : "unix";
  activate(detected);
})();

// Convert UTC <time data-local-time> timestamps into the visitor's local timezone
(function initLocalTimes() {
  const nodes = document.querySelectorAll("time[datetime][data-local-time]");
  if (nodes.length === 0 || typeof Intl === "undefined") return;

  const lang = document.documentElement.lang || undefined;
  const dateFmt = new Intl.DateTimeFormat(lang, { dateStyle: "medium" });
  // dateStyle/timeStyle cannot be combined with timeZoneName (a TypeError that stopped every script after this one)
  const dateTimeFmt = new Intl.DateTimeFormat(lang, {
    year: "numeric", month: "short", day: "numeric",
    hour: "2-digit", minute: "2-digit",
    timeZoneName: "short"
  });

  nodes.forEach((el) => {
    const raw = el.getAttribute("datetime");
    const parsed = raw ? new Date(raw) : null;
    if (!parsed || Number.isNaN(parsed.getTime())) return;
    el.textContent = el.dataset.localTime === "date"
      ? dateFmt.format(parsed)
      : dateTimeFmt.format(parsed);
  });
})();

// Add copy buttons to every <pre> inside .markdown-body (recipe manuals, /commands, READMEs)
function addMarkdownCopyButtons(root) {
  const isPt = (document.documentElement.lang || "").toLowerCase().startsWith("pt");
  const labelCopy = isPt ? "Copiar" : "Copy";
  const labelCopied = isPt ? "Copiado!" : "Copied!";
  const labelFallback = isPt ? "Selecione e copie" : "Select and copy";

  root.querySelectorAll("pre").forEach((pre) => {
    if (pre.querySelector(".copy-code")) return;
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "copy-code";
    btn.textContent = labelCopy;
    btn.addEventListener("click", async () => {
      const text = pre.querySelector("code")?.textContent ?? pre.textContent ?? "";
      try { await navigator.clipboard.writeText(text); btn.textContent = labelCopied; }
      catch (_) { btn.textContent = labelFallback; }
      setTimeout(() => { btn.textContent = labelCopy; }, 2000);
    });
    pre.appendChild(btn);
  });
}

document.querySelectorAll(".markdown-body").forEach(addMarkdownCopyButtons);

// Recipe manual: "Read the manual" opens it in a reading window (a native <dialog>). Without
// JavaScript the button is a link to the same manual, in the page (#manual).
(function initRecipeManual() {
  const dialog = document.getElementById("manual-dialog");
  const source = document.getElementById("manual-body");
  if (!dialog || !source || typeof dialog.showModal !== "function") return;
  const body = dialog.querySelector(".manual-dialog-body");

  function open() {
    if (!body.hasChildNodes()) {
      body.innerHTML = source.innerHTML;
      addMarkdownCopyButtons(body);
    }
    if (!dialog.open) dialog.showModal();
  }

  addMarkdownCopyButtons(source);
  document.querySelectorAll("[data-manual-open]").forEach((a) =>
    a.addEventListener("click", (e) => { e.preventDefault(); open(); history.replaceState(null, "", "#manual"); }));
  dialog.querySelector("[data-manual-close]")?.addEventListener("click", () => dialog.close());
  dialog.addEventListener("click", (e) => { if (e.target === dialog) dialog.close(); });   // a click on the backdrop
  dialog.addEventListener("close", () => {
    if (location.hash === "#manual") history.replaceState(null, "", location.pathname + location.search);
  });
  if (location.hash === "#manual") open();
})();
