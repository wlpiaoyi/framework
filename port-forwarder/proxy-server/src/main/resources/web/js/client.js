/**
 * 单个客户端页面。从地址栏读取 {@code clientId}，展示状态和映射。
 * 未登录时接口返回 40100，由 api.js 送回登录页。
 */
(function () {
  function currentClientId() {
    return new URLSearchParams(location.search).get("clientId") || "";
  }

  function validClientId(value) {
    return /^[A-Za-z0-9-]{1,64}$/.test(value);
  }

  async function reload() {
    const clientId = currentClientId();
    LanproxyClients.setError("");
    if (!validClientId(clientId)) {
      LanproxyClients.setError(LanproxyI18n.t("missingClientId"));
      document.getElementById("client-detail").innerHTML = "";
      return;
    }
    const detail = await LanproxyApi.request("/client/detail", {
      clientId: clientId,
      page: LanproxyMappings.page(),
      pageSize: LanproxyMappings.pageSize()
    });
    document.getElementById("current-view-label").textContent = detail.clientId;
    LanproxyMappings.render(detail);
  }

  async function boot() {
    LanproxyI18n.bindSwitcher();
    LanproxyTheme.bindSwitcher();
    await LanproxyI18n.load(LanproxyI18n.detectLanguage());
    LanproxyUi.bind();
    document.getElementById("logout-btn").addEventListener("click", async function () {
      if (!await LanproxyUi.confirm(LanproxyI18n.t("confirmLogout"))) return;
      try {
        await LanproxyApi.request("/logout", {});
      } finally {
        location.href = "/";
      }
    });
    document.addEventListener("lanproxy:lang", function () {
      reload().catch(function (error) { LanproxyClients.setError(error.message); });
    });
    try {
      await reload();
    } catch (error) {
      if (error.code !== 40100) {
        LanproxyClients.setError(error.message);
      }
    }
  }

  window.LanproxyClientPage = { reload: reload };
  boot();
})();
