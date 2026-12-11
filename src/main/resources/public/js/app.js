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

// Copy AI prompt button on /create
(function initCopyButtons() {
  const btn = document.getElementById("copy-prompt-btn");
  const source = document.getElementById("ai-prompt");
  const status = document.getElementById("copy-status");
  if (!btn || !source) return;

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
})();
