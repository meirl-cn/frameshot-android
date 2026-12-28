(() => {
  const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
  const fallbackRelease = {
    versionCode: 19,
    versionName: "1.2.16",
    downloadUrl: "https://github.com/meirl-cn/frameshot-android/releases/download/v1.2.16/FrameShot-1.2.16-release.apk",
    changelog: [
      "截图悬浮预览小窗全新重构：独立玻璃配色、局部毛玻璃、极简图标与圆形关闭按钮",
      "参数调节面板支持下拉收起、上拉展开，面板顶边跟手移动且抓手不再跳动",
      "关闭自动截图控件的额外背景，修复悬浮预览窗口定位",
    ],
  };

  function safeHttpsUrl(value) {
    try {
      const url = new URL(value);
      return url.protocol === "https:" ? url.href : null;
    } catch {
      return null;
    }
  }

  function updateReleaseSchema(versionName, downloadUrl) {
    const schemaNode = document.getElementById("app-schema");
    if (!schemaNode) return;

    try {
      const schema = JSON.parse(schemaNode.textContent);
      schema.softwareVersion = versionName;
      schema.downloadUrl = downloadUrl;
      schemaNode.textContent = JSON.stringify(schema, null, 2);
    } catch {
      // Keep the static structured data if it cannot be parsed.
    }
  }

  function applyRelease(release) {
    if (!release || !Number.isInteger(release.versionCode) || typeof release.versionName !== "string") return;
    if (release.versionCode < fallbackRelease.versionCode) return;
    const versionName = release.versionName.trim();
    const downloadUrl = safeHttpsUrl(release.downloadUrl);
    if (!versionName || !downloadUrl) return;

    document.querySelectorAll("[data-version]").forEach((node) => {
      node.textContent = `v${versionName}`;
    });
    document.querySelectorAll("[data-version-code]").forEach((node) => {
      node.textContent = String(release.versionCode);
    });
    document.querySelectorAll("[data-download-link]").forEach((link) => {
      link.href = downloadUrl;
    });

    if (Array.isArray(release.changelog)) {
      const items = release.changelog
        .filter((line) => typeof line === "string" && line.trim())
        .slice(0, 20);
      const list = document.getElementById("changelog");
      if (list && items.length > 0) {
        list.replaceChildren(
          ...items.map((line) => {
            const item = document.createElement("li");
            item.textContent = line.trim();
            return item;
          }),
        );
      }
    }

    updateReleaseSchema(versionName, downloadUrl);
  }

  applyRelease(fallbackRelease);

  const manifestController = new AbortController();
  const manifestTimeout = window.setTimeout(() => manifestController.abort(), 7000);

  fetch(
    `https://raw.githubusercontent.com/meirl-cn/frameshot-android/main/update.json?t=${Date.now()}`,
    { cache: "no-store", signal: manifestController.signal },
  )
    .then((response) => {
      if (!response.ok) throw new Error("manifest request failed");
      return response.json();
    })
    .then(applyRelease)
    .catch(() => {
      // Keep the bundled release information when GitHub Raw is unavailable.
    })
    .finally(() => window.clearTimeout(manifestTimeout));

  const yearNode = document.getElementById("year");
  if (yearNode) yearNode.textContent = String(new Date().getFullYear());

  const header = document.querySelector(".site-header");
  const menuToggle = document.querySelector(".menu-toggle");
  const mobileNav = document.getElementById("mobile-nav");

  function setMenu(open) {
    if (!menuToggle || !mobileNav) return;
    menuToggle.setAttribute("aria-expanded", String(open));
    menuToggle.setAttribute("aria-label", open ? "关闭导航菜单" : "打开导航菜单");
    mobileNav.classList.toggle("is-open", open);
    document.body.classList.toggle("menu-open", open);
  }

  if (menuToggle && mobileNav) {
    menuToggle.addEventListener("click", () => {
      setMenu(menuToggle.getAttribute("aria-expanded") !== "true");
    });

    mobileNav.addEventListener("click", (event) => {
      if (event.target.closest("a")) setMenu(false);
    });

    document.addEventListener("click", (event) => {
      if (menuToggle.getAttribute("aria-expanded") !== "true") return;
      if (header?.contains(event.target) || mobileNav.contains(event.target)) return;
      setMenu(false);
    });

    document.addEventListener("keydown", (event) => {
      if (event.key !== "Escape" || menuToggle.getAttribute("aria-expanded") !== "true") return;
      setMenu(false);
      menuToggle.focus();
    });

    const desktopQuery = window.matchMedia("(min-width: 721px)");
    desktopQuery.addEventListener("change", (event) => {
      if (event.matches) setMenu(false);
    });
  }

  if (header) {
    let headerFrame = 0;
    const updateHeader = () => {
      header.classList.toggle("is-scrolled", window.scrollY > 12);
      headerFrame = 0;
    };
    window.addEventListener(
      "scroll",
      () => {
        if (!headerFrame) headerFrame = window.requestAnimationFrame(updateHeader);
      },
      { passive: true },
    );
    updateHeader();
  }

  const sectionLinks = [...document.querySelectorAll("[data-section-link]")];
  function markActiveSection(sectionId) {
    sectionLinks.forEach((link) => {
      const isActive = sectionId !== null && link.dataset.sectionLink === sectionId;
      link.classList.toggle("is-active", isActive);
      if (isActive) {
        link.setAttribute("aria-current", "location");
      } else {
        link.removeAttribute("aria-current");
      }
    });
  }

  if ("IntersectionObserver" in window && sectionLinks.length > 0) {
    const sectionObserver = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (!entry.isIntersecting) return;
          markActiveSection(entry.target.dataset.sectionId || null);
        });
      },
      { rootMargin: "-38% 0px -52% 0px", threshold: 0 },
    );

    const observedSections = new Set();
    sectionLinks.forEach((link) => {
      const section = document.getElementById(link.dataset.sectionLink);
      if (!section || observedSections.has(section)) return;
      section.dataset.sectionId = section.id;
      observedSections.add(section);
      sectionObserver.observe(section);
    });

    const heroSection = document.querySelector(".hero");
    if (heroSection) {
      heroSection.dataset.sectionId = "";
      sectionObserver.observe(heroSection);
    }
  }

  const revealNodes = [...document.querySelectorAll(".reveal")];
  function revealAll() {
    revealNodes.forEach((node) => node.classList.add("is-visible"));
  }

  if (reducedMotion.matches || !("IntersectionObserver" in window)) {
    revealAll();
  } else {
    const revealObserver = new IntersectionObserver(
      (entries, observer) => {
        entries.forEach((entry) => {
          if (!entry.isIntersecting) return;
          entry.target.classList.add("is-visible");
          observer.unobserve(entry.target);
        });
      },
      { threshold: 0.12, rootMargin: "0px 0px -7% 0px" },
    );
    revealNodes.forEach((node) => revealObserver.observe(node));
  }

  reducedMotion.addEventListener("change", (event) => {
    if (event.matches) revealAll();
  });

  const heroStage = document.querySelector(".hero-stage");
  const finePointer = window.matchMedia("(pointer: fine) and (hover: hover) and (min-width: 981px)");
  let parallaxFrame = 0;
  let pointerX = 0;
  let pointerY = 0;

  function renderParallax() {
    parallaxFrame = 0;
    if (!heroStage) return;
    heroStage.style.setProperty("--hero-px", pointerX.toFixed(3));
    heroStage.style.setProperty("--hero-py", pointerY.toFixed(3));
  }

  function queueParallax() {
    if (!parallaxFrame) parallaxFrame = window.requestAnimationFrame(renderParallax);
  }

  function resetParallax() {
    pointerX = 0;
    pointerY = 0;
    queueParallax();
  }

  function canUseParallax() {
    return Boolean(heroStage) && finePointer.matches && !reducedMotion.matches;
  }

  if (heroStage) {
    heroStage.addEventListener("pointermove", (event) => {
      if (!canUseParallax() || event.pointerType === "touch") return;
      const bounds = heroStage.getBoundingClientRect();
      const x = ((event.clientX - bounds.left) / bounds.width) * 2 - 1;
      const y = ((event.clientY - bounds.top) / bounds.height) * 2 - 1;
      pointerX = Math.max(-1, Math.min(1, x));
      pointerY = Math.max(-1, Math.min(1, y));
      queueParallax();
    });
    heroStage.addEventListener("pointerleave", resetParallax);
    heroStage.addEventListener("pointercancel", resetParallax);
    window.addEventListener("blur", resetParallax);
  }

  finePointer.addEventListener("change", resetParallax);
  reducedMotion.addEventListener("change", resetParallax);

  const lightbox = document.getElementById("lightbox");
  const lightboxImage = document.getElementById("lightbox-image");
  const lightboxCaption = document.getElementById("lightbox-caption");

  if (lightbox && lightboxImage && lightboxCaption) {
    document.querySelectorAll("[data-preview]").forEach((button) => {
      button.addEventListener("click", () => {
        const source = button.getAttribute("data-preview");
        if (!source) return;
        const caption = button.getAttribute("data-caption") || "壳图界面预览";
        lightboxImage.src = source;
        lightboxImage.alt = caption;
        lightboxCaption.textContent = caption;
        lightbox.showModal();
      });
    });

    lightbox.querySelector(".lightbox-close").addEventListener("click", () => {
      lightbox.close();
    });

    lightbox.addEventListener("click", (event) => {
      if (event.target === lightbox) lightbox.close();
    });

    lightbox.addEventListener("close", () => {
      lightboxImage.removeAttribute("src");
      lightboxImage.alt = "";
    });
  }
})();
