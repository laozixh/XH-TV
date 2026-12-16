/*
 * Independent kids-mode wallpaper page.
 *
 * The page is the parent center's 用户配置 → 儿童壁纸 module, reused verbatim: the HTML loads
 * parent.js / parent.css and this file boots it straight into the wallpaper page. The only
 * job here is translating that module's host callbacks (/api/parent/… paths) onto this
 * service's own api/* routes.
 *
 * There is no parent PIN and no editor lease. The per-scan session id in the address is the
 * authorization: the TV binds it to one child when the QR code is shown, and every route
 * below is scoped by it. Writes always re-render the snapshot the TV returns instead of
 * assuming the write succeeded.
 *
 * The phone app opens the same page in its own WebView and marks the link with #embed=phone.
 * That WebView has no browser back button, so the page's bar shows one and asks the host to
 * close through a private URL scheme; a scanned code keeps its browser chrome instead.
 */
(function () {
  "use strict";

  const LANGS = ["zh", "en", "ru", "uk", "kk"];
  const TEXT = {
    zh: {
      expired: "这个设置页面已失效",
      expiredHint: "请在电视上重新打开【个性化】并扫码。",
      failed: "页面加载失败",
      failedHint: "请稍后重试，或回到电视重新扫码。",
    },
    en: {
      expired: "This settings page has expired",
      expiredHint: "Open Personalization on the TV and scan the code again.",
      failed: "The page failed to load",
      failedHint: "Try again in a moment, or scan the code on the TV again.",
    },
    ru: {
      expired: "Страница настроек устарела",
      expiredHint: "Откройте «Персонализацию» на телевизоре и отсканируйте код снова.",
      failed: "Не удалось загрузить страницу",
      failedHint: "Попробуйте ещё раз или отсканируйте код на телевизоре заново.",
    },
    uk: {
      expired: "Сторінка налаштувань застаріла",
      expiredHint: "Відкрийте «Персоналізацію» на телевізорі та відскануйте код ще раз.",
      failed: "Не вдалося завантажити сторінку",
      failedHint: "Спробуйте ще раз або відскануйте код на телевізорі знову.",
    },
    kk: {
      expired: "Параметрлер беті ескірді",
      expiredHint: "Теледидарда «Дербестендіру» бөлімін ашып, кодты қайта сканерлеңіз.",
      failed: "Бетті жүктеу мүмкін болмады",
      failedHint: "Сәл кейінірек қайталап көріңіз немесе теледидардағы кодты қайта сканерлеңіз.",
    },
  };

  /** Parent-center media routes → the action names this service's api/action accepts. */
  const ACTIONS = {
    "/api/parent/media/refresh": "REFRESH_MEDIA",
    "/api/parent/media/download": "DOWNLOAD_MEDIA",
    "/api/parent/media/cancel": "CANCEL_MEDIA",
    "/api/parent/media/delete": "DELETE_MEDIA",
    "/api/parent/media/wallpaper": "SAVE_WALLPAPER",
    "/api/parent/media/quiz": "SAVE_QUIZ",
    "/api/parent/media/audio/refresh": "REFRESH_AUDIO",
    "/api/parent/media/audio/download": "DOWNLOAD_AUDIO",
    "/api/parent/media/audio/cancel": "CANCEL_AUDIO",
    "/api/parent/media/audio/select": "SELECT_AUDIO",
    "/api/parent/media/audio/delete": "DELETE_AUDIO",
    "/api/parent/media/dictation": "SAVE_DICTATION_SOUNDS",
  };

  let session = null;
  let capabilities = {};
  let lang = detectLang();
  let dead = false;
  const EMBEDDED = (function () {
    try {
      return new URLSearchParams(location.hash.replace(/^#/, "")).get("embed") === "phone";
    } catch (_) {
      return false;
    }
  })();

  function detectLang() {
    const tags = (navigator.languages && navigator.languages.length)
      ? navigator.languages
      : [navigator.language || ""];
    for (const tag of tags) {
      const short = String(tag || "").slice(0, 2).toLowerCase();
      if (LANGS.includes(short)) return short;
    }
    return "zh";
  }

  function text(key) {
    const table = TEXT[lang] || TEXT.zh;
    return table[key] || TEXT.zh[key] || "";
  }

  function showFatal(key) {
    if (dead) return;
    dead = true;
    const box = document.getElementById("kidswallFatal");
    const title = box && box.querySelector(".kw-fatal-title");
    const hint = box && box.querySelector(".kw-fatal-text");
    if (title) title.textContent = text(key);
    if (hint) hint.textContent = text(key + "Hint");
    if (box) box.hidden = false;
  }

  /** Snapshot adopted by the page must keep the shell facts render() reads every repaint. */
  function wrapped(snapshot) {
    return { media: snapshot || {}, capabilities: capabilities };
  }

  function failure(code, status, data) {
    const error = new Error(code);
    error.code = code;
    error.status = status;
    error.data = data;
    if (status === 410) showFatal("expired");
    return error;
  }

  async function fetchJson(path, options) {
    let response;
    try {
      response = await fetch(path, options);
    } catch (_) {
      throw failure("NETWORK", 0, null);
    }
    let data = null;
    try { data = await response.json(); } catch (_) { data = null; }
    if (!response.ok) {
      throw failure((data && data.error) || ("HTTP_" + response.status), response.status, data);
    }
    return data;
  }

  async function action(name, body) {
    const data = await fetchJson("api/action", {
      method: "POST",
      headers: { "Content-Type": "application/json", "x-kidswall": "1" },
      body: JSON.stringify(Object.assign({ action: name }, body || {})),
      cache: "no-store",
    });
    if (!data || !data.ok) throw failure("INVALID_ACTION_RESPONSE", 0, data);
    return data;
  }

  // ---------------------------------------------------------------- host callbacks

  function gatePayload() {
    return { status: "READY", mode: session && session.cloud ? "CLOUD" : "LOCAL" };
  }

  function request(path, options) {
    const opts = options || {};
    const route = String(path || "");
    if (route === "/api/parent/gate") {
      return Promise.resolve({ gate: gatePayload() });
    }
    // The page holds no editor lease; these calls only keep its lease checks quiet.
    if (route === "/api/parent/heartbeat" || route === "/api/parent/release" ||
        route === "/api/parent/sensitive/release") {
      return Promise.resolve({ ok: true });
    }
    if (route === "/api/parent/media") {
      return fetchJson("api/snapshot", { cache: "no-store" })
        .then((data) => ({ ok: true, media: data.snapshot || {} }));
    }
    // Playback streams straight from this service, so the ticket value is a placeholder.
    if (route === "/api/parent/media/ticket" ||
        route === "/api/parent/media/audio/ticket") {
      return Promise.resolve({ ticket: "kidswall" });
    }
    const name = ACTIONS[route];
    if (name) {
      return action(name, opts.body).then((data) => ({
        ok: true,
        messageKey: data.messageKey,
        snapshot: data.snapshot ? wrapped(data.snapshot) : undefined,
      })).catch((error) => {
        // A failed write still answers with a snapshot. The page adopts it from
        // error.data, so it has to carry the shell facts like every other snapshot.
        if (error && error.data && error.data.snapshot) {
          error.data = Object.assign({}, error.data, {
            snapshot: wrapped(error.data.snapshot),
          });
        }
        throw error;
      });
    }
    return Promise.reject(failure("UNSUPPORTED", 0, null));
  }

  function upload(path, file, editorToken, onProgress) {
    const route = String(path || "");
    const query = route.indexOf("?") < 0 ? "" : route.slice(route.indexOf("?"));
    let target = "";
    if (route.indexOf("/api/parent/intro-video") === 0) {
      target = "api/upload/media" + query;
    } else if (route.indexOf("/api/parent/audio") === 0) {
      target = "api/upload/audio" + query;
    } else {
      return Promise.reject(failure("UNSUPPORTED", 0, null));
    }
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      xhr.open("POST", target, true);
      xhr.setRequestHeader("Content-Type", "application/octet-stream");
      xhr.setRequestHeader("x-kidswall", "1");
      xhr.responseType = "text";
      // A wallpaper film has no fixed size cap since V66; scale the stall guard with its size
      // (one second per 64 KiB, never below the old 15 minutes) instead of cutting a large
      // upload that is still making progress.
      const bytes = Number(file && file.size) || 0;
      xhr.timeout = Math.max(900000, Math.ceil(bytes / (64 * 1024)) * 1000);
      if (typeof onProgress === "function") {
        xhr.upload.onprogress = (event) => {
          if (event && event.lengthComputable) onProgress(event.loaded, event.total);
        };
      }
      xhr.onload = () => {
        let data = null;
        try {
          data = xhr.responseText ? JSON.parse(xhr.responseText) : null;
        } catch (_) {
          data = null;
        }
        if (xhr.status >= 200 && xhr.status < 300) {
          resolve({
            ok: true,
            uploadedId: data && data.uploadedId,
            snapshot: data && data.snapshot ? wrapped(data.snapshot) : undefined,
          });
          return;
        }
        reject(failure(
          (data && data.error) || ("HTTP_" + xhr.status),
          xhr.status,
          data && data.snapshot ? { snapshot: wrapped(data.snapshot) } : data
        ));
      };
      xhr.onerror = () => reject(failure("NETWORK", 0, null));
      xhr.ontimeout = () => reject(failure("NETWORK", 0, null));
      xhr.onabort = () => reject(failure("NETWORK", 0, null));
      xhr.send(file);
    });
  }

  async function blob(path) {
    const route = String(path || "");
    const query = route.indexOf("/api/parent/media/poster") === 0
      ? route.slice("/api/parent/media/poster".length)
      : "";
    const response = await fetch("api/poster" + query, { cache: "no-store" });
    if (!response.ok) throw failure("HTTP_" + response.status, response.status, null);
    return response.blob();
  }

  // ------------------------------------------------------------------- page assets

  /**
   * The snapshot rewrites every local cover to `api/poster?id=…`, so the page draws those
   * as plain <img> sources. These two URLs are the only other media the page loads.
   */
  function mediaUrl(path) {
    const route = String(path || "");
    if (route.indexOf("/api/parent/media/audio/file") === 0) {
      return "api/audio" + route.slice("/api/parent/media/audio/file".length);
    }
    if (route.indexOf("/api/parent/media/file") === 0) {
      return "api/media" + route.slice("/api/parent/media/file".length);
    }
    return route.replace(/^\/api\/parent\//, "api/");
  }

  const host = {
    lang: () => lang,
    url: mediaUrl,
    request: request,
    upload: upload,
    blob: blob,
    gateMode: () => (session && session.cloud ? "CLOUD" : "LOCAL"),
    deviceKind: () => (session && session.deviceKind) || "",
    editingSubjectId: () => "",
    refreshQuizState: () => { /* the parent center's quiz tab does not exist here */ },
  };

  if (EMBEDDED) {
    // The activity intercepts this scheme and closes the page. A scanned code never sets
    // the flag, so its browser's back button remains the only way out.
    host.back = function () { location.href = "planyourtv-kidswall://back"; };
  }

  async function boot() {
    if (!window.ParentCenterUI || typeof window.ParentCenterUI.openKidsWall !== "function") {
      showFatal("failed");
      return;
    }
    try {
      const data = await fetchJson("api/session", { cache: "no-store" });
      session = (data && data.session) || data;
    } catch (_) {
      showFatal("expired");
      return;
    }
    let media = {};
    try {
      const data = await fetchJson("api/snapshot", { cache: "no-store" });
      media = data.snapshot || {};
      if (data.session) session = data.session;
    } catch (_) {
      if (!dead) showFatal("failed");
      return;
    }
    if (session.deviceKind) capabilities = { deviceKind: session.deviceKind };
    try {
      window.ParentCenterUI.openKidsWall(host, media, lang);
    } catch (_) {
      showFatal("failed");
    }
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", boot);
  } else {
    boot();
  }
})();
