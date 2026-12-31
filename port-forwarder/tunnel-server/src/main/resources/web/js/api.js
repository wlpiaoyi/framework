(function (global) {
  function t(key) {
    return global.TunnelI18n ? TunnelI18n.t(key) : key;
  }

  async function request(path, body) {
    const response = await fetch(path, {
      method: "POST",
      credentials: "same-origin",
      headers: { "Content-Type": "application/json; charset=utf-8" },
      body: JSON.stringify(body || {})
    });
    let payload;
    try {
      payload = await response.json();
    } catch (error) {
      throw new Error(t("invalidResponse"));
    }
    if (payload.code === 40100) {
      if (!location.pathname.endsWith("/") && !location.pathname.endsWith("/index.html")) {
        location.href = "/";
      }
      const error = new Error(payload.message || "unauthorized");
      error.code = 40100;
      throw error;
    }
    if (payload.code !== 20000) {
      const error = new Error(payload.message || "request failed");
      error.code = payload.code;
      throw error;
    }
    return payload.data;
  }

  function formatBytes(value) {
    const number = Number(value || 0);
    if (number < 1024) return number + " B";
    if (number < 1024 * 1024) return (number / 1024).toFixed(1) + " KB";
    if (number < 1024 * 1024 * 1024) return (number / 1024 / 1024).toFixed(1) + " MB";
    return (number / 1024 / 1024 / 1024).toFixed(1) + " GB";
  }

  function formatTime(value) {
    if (value == null) return "-";
    const locale = global.TunnelI18n && TunnelI18n.current() === "zh-CN" ? "zh-CN" : "en";
    return new Date(value).toLocaleString(locale);
  }

  function formatDuration(ms) {
    const total = Math.max(0, Math.floor((ms || 0) / 1000));
    const hours = Math.floor(total / 3600);
    const minutes = Math.floor((total % 3600) / 60);
    const seconds = total % 60;
    if (global.TunnelUi) {
      return TunnelUi.format(t("durationValue"), { hours: hours, minutes: minutes, seconds: seconds });
    }
    return hours + "h " + minutes + "m " + seconds + "s";
  }

  async function logout() {
    if (global.TunnelUi) {
      if (!await TunnelUi.confirm(t("confirmLogout"))) return;
    } else if (!confirm(t("confirmLogout"))) {
      return;
    }
    await request("/logout", {});
    location.href = "/";
  }

  global.TunnelApi = { request, formatBytes, formatTime, formatDuration, logout };
})(window);
