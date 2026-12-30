/**
 * 管理台入口。先确认会话，再加载客户端列表。
 * 左侧导航只切换客户端页和统计页，不引入前端路由。
 */
(function () {
  function showView(name) {
    document.getElementById("view-clients").classList.toggle("hidden", name !== "clients");
    document.getElementById("view-metrics").classList.toggle("hidden", name !== "metrics");
    document.querySelectorAll(".sidebar button").forEach(function (button) {
      button.classList.toggle("active", button.dataset.view === name);
    });
    document.getElementById("current-view-label").setAttribute("data-i18n", name);
    document.getElementById("current-view-label").textContent = LanproxyI18n.t(name);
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
    if (new URLSearchParams(location.search).get("view") === "metrics") {
      showView("metrics");
    }
    document.querySelectorAll(".sidebar button").forEach(function (button) {
      button.addEventListener("click", function () { showView(button.dataset.view); });
    });
    document.getElementById("logout-btn").addEventListener("click", async function () {
      if (!await LanproxyUi.confirm(LanproxyI18n.t("confirmLogout"))) return;
      try {
        await LanproxyApi.request("/logout", {});
      } finally {
        location.href = "/";
      }
    });
    document.addEventListener("lanproxy:lang", function () {
      const active = document.querySelector(".sidebar button.active");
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
