/**
 * 管理台入口。先确认会话，再加载客户端列表。
 * 顶部导航在客户端页和统计页之间切换，不引入前端路由。
 */
(function () {
  function showView(name) {
    document.getElementById("view-clients").classList.toggle("hidden", name !== "clients");
    document.getElementById("view-metrics").classList.toggle("hidden", name !== "metrics");
    document.querySelectorAll(".nav a").forEach(function (link) {
      link.classList.toggle("active", link.dataset.view === name);
    });
    const title = document.getElementById("page-title");
    title.setAttribute("data-i18n", name);
    title.textContent = LanproxyI18n.t(name);
    document.title = LanproxyI18n.t(name);
    if (name === "metrics") {
      LanproxyMetrics.load(false).catch(function (error) { LanproxyClients.setError(error.message); });
    }
  }

  async function boot() {
    LanproxyI18n.bindSwitcher();
    LanproxyTheme.bindSwitcher();
    await LanproxyI18n.load(LanproxyI18n.detectLanguage());
    LanproxyUi.bind();
    LanproxyClients.bind();
    LanproxyMetrics.bind();
    const view = new URLSearchParams(location.search).get("view") === "metrics" ? "metrics" : "clients";
    showView(view);
    document.getElementById("logout-btn").addEventListener("click", async function () {
      if (!await LanproxyUi.confirm(LanproxyI18n.t("confirmLogout"))) return;
      try {
        await LanproxyApi.request("/logout", {});
      } finally {
        location.href = "/";
      }
    });
    document.addEventListener("lanproxy:lang", function () {
      const active = document.querySelector(".nav a.active");
      if (active) showView(active.dataset.view);
    });
    try {
      await LanproxyClients.refresh();
    } catch (error) {
      if (error.code !== 40100) {
        LanproxyClients.setError(error.message);
      }
    }
  }

  boot();
})();
