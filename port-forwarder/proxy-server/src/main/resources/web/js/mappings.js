/**
 * 按当前客户端维护映射。内网目标拆成主机和端口两个输入框，避免 IPv6 被第一个冒号拆错。
 * 保存成功后立即刷新详情，服务器侧监听也会热更新。
 */
(function (global) {
  const PAGE_SIZE = 15;
  const state = {
    page: 1,
    pageSize: PAGE_SIZE,
    clientId: null
  };

  function t(key) {
    return LanproxyI18n.t(key);
  }

  function parsePort(value) {
    if (!/^\d+$/.test(value)) return null;
    const port = Number(value);
    return port >= 1 && port <= 65535 ? port : null;
  }

  function mappingForm(mapping) {
    const current = mapping || { name: "", inetPort: "", lanHost: "", lanPort: "" };
    const portField = mapping
      ? "<label data-i18n=\"inetPort\"></label><input id=\"mapping-inet-port\" value=\"" + LanproxyClients.escapeHtml(current.inetPort) + "\" disabled>" +
        "<label data-i18n=\"newInetPort\"></label><input id=\"mapping-new-port\" value=\"" + LanproxyClients.escapeHtml(current.inetPort) + "\">"
      : "<label data-i18n=\"inetPort\"></label><input id=\"mapping-inet-port\" value=\"" + LanproxyClients.escapeHtml(current.inetPort) + "\">";
    return "<label data-i18n=\"name\"></label><input id=\"mapping-name\" value=\"" + LanproxyClients.escapeHtml(current.name) + "\">" +
      portField +
      "<label data-i18n=\"lanHost\"></label><input id=\"mapping-lan-host\" value=\"" + LanproxyClients.escapeHtml(current.lanHost) + "\">" +
      "<label data-i18n=\"lanPort\"></label><input id=\"mapping-lan-port\" value=\"" + LanproxyClients.escapeHtml(current.lanPort) + "\">" +
      "<p class=\"error\" id=\"dialog-error\"></p>";
  }

  function readForm(isUpdate) {
    const name = document.getElementById("mapping-name").value.trim();
    const inetPort = parsePort(document.getElementById("mapping-inet-port").value.trim());
    const newInetPort = isUpdate ? parsePort(document.getElementById("mapping-new-port").value.trim()) : inetPort;
    const lanHost = document.getElementById("mapping-lan-host").value.trim();
    const lanPort = parsePort(document.getElementById("mapping-lan-port").value.trim());
    if (!name || name.length > 64) return { error: t("invalidName") };
    if (inetPort == null || newInetPort == null || lanPort == null) return { error: t("invalidPort") };
    if (!lanHost) return { error: t("invalidHost") };
    return { name: name, inetPort: inetPort, newInetPort: newInetPort, lanHost: lanHost, lanPort: lanPort };
  }

  function render(detail) {
    const root = document.getElementById("client-detail");
    root.classList.remove("hidden");
    if (state.clientId !== detail.clientId) {
      state.clientId = detail.clientId;
      state.page = 1;
    }
    state.page = detail.page || state.page;
    state.pageSize = detail.pageSize || PAGE_SIZE;
    const total = detail.total || 0;
    const online = detail.status === 1;
    const rows = (detail.mappings || []).map(function (mapping) {
      const enabled = mapping.enabled !== false;
      return "<tr>" +
        "<td>" + LanproxyClients.escapeHtml(mapping.name) + "</td>" +
        "<td>" + LanproxyClients.escapeHtml(mapping.inetPort) + "</td>" +
        "<td>" + LanproxyClients.escapeHtml(mapping.lanHost) + ":" + LanproxyClients.escapeHtml(mapping.lanPort) + "</td>" +
        "<td class=\"" + (enabled ? "status-online" : "status-offline") + "\">" +
        LanproxyClients.escapeHtml(enabled ? t("enabled") : t("disabled")) + "</td>" +
        "<td class=\"actions\">" +
        "<button type=\"button\" class=\"secondary\" data-toggle-port=\"" + mapping.inetPort + "\" data-enabled=\"" + enabled + "\">" +
        LanproxyClients.escapeHtml(enabled ? t("disable") : t("enable")) + "</button>" +
        "<button type=\"button\" class=\"secondary\" data-edit-port=\"" + mapping.inetPort + "\">" + LanproxyClients.escapeHtml(t("edit")) + "</button>" +
        "<button type=\"button\" class=\"danger\" data-delete-port=\"" + mapping.inetPort + "\">" + LanproxyClients.escapeHtml(t("delete")) + "</button>" +
        "</td></tr>";
    }).join("");
    root.innerHTML =
      "<div class=\"topbar\"><div><h2>" + LanproxyClients.escapeHtml(detail.name) + "</h2>" +
      "<p class=\"muted\">" + LanproxyClients.escapeHtml(detail.clientId) + " · " +
      "<span class=\"" + (online ? "status-online" : "status-offline") + "\">" + LanproxyClients.escapeHtml(online ? t("online") : t("offline")) + "</span></p></div>" +
      "<button type=\"button\" id=\"show-create-mapping\" data-i18n=\"addMapping\"></button></div>" +
      "<h3 data-i18n=\"mappings\"></h3>" +
      (rows
        ? "<div class=\"table-scroll\"><table><thead><tr><th>" + LanproxyClients.escapeHtml(t("name")) + "</th><th>" + LanproxyClients.escapeHtml(t("inetPort")) +
          "</th><th>" + LanproxyClients.escapeHtml(t("lanHost")) + "</th><th>" + LanproxyClients.escapeHtml(t("status")) +
          "</th><th>" + LanproxyClients.escapeHtml(t("actions")) + "</th></tr></thead><tbody>" + rows + "</tbody></table></div>" +
          LanproxyUi.pagerHtml(state.page, state.pageSize, total)
        : "<p class=\"muted\">" + LanproxyClients.escapeHtml(t("emptyMappings")) + "</p>");
    LanproxyI18n.apply(root);
    LanproxyUi.bindPager(root, state.page, function (page) {
      state.page = page;
      if (global.LanproxyClientPage) {
        global.LanproxyClientPage.reload().catch(function (error) {
          LanproxyClients.setError(error.message);
        });
      }
    });
    document.getElementById("show-create-mapping").addEventListener("click", function () {
      showCreate(detail.clientId);
    });
    root.querySelectorAll("[data-toggle-port]").forEach(function (button) {
      button.addEventListener("click", function () {
        toggle(detail.clientId, Number(button.dataset.togglePort), button.dataset.enabled !== "true");
      });
    });
    root.querySelectorAll("[data-edit-port]").forEach(function (button) {
      button.addEventListener("click", function () {
        const mapping = detail.mappings.find(function (item) { return String(item.inetPort) === button.dataset.editPort; });
        showEdit(detail.clientId, mapping);
      });
    });
    root.querySelectorAll("[data-delete-port]").forEach(function (button) {
      button.addEventListener("click", function () {
        remove(detail.clientId, Number(button.dataset.deletePort));
      });
    });
  }

  function showCreate(clientId) {
    LanproxyClients.openDialog("<h2 data-i18n=\"addMapping\"></h2>" + mappingForm(null) +
      "<div class=\"actions\"><button type=\"button\" id=\"save-mapping\" data-i18n=\"save\"></button>" +
      "<button type=\"button\" class=\"secondary\" id=\"close-dialog\" data-i18n=\"cancel\"></button></div>");
    document.getElementById("close-dialog").addEventListener("click", LanproxyClients.closeDialog);
    document.getElementById("save-mapping").addEventListener("click", async function () {
      const form = readForm(false);
      if (form.error) {
        document.getElementById("dialog-error").textContent = form.error;
        return;
      }
      try {
        await LanproxyApi.request("/mapping/create", {
          clientId: clientId,
          name: form.name,
          inetPort: form.inetPort,
          lanHost: form.lanHost,
          lanPort: form.lanPort
        });
        LanproxyClients.closeDialog();
        await LanproxyClients.reloadAfterChange();
      } catch (error) {
        document.getElementById("dialog-error").textContent = error.message;
      }
    });
  }

  function showEdit(clientId, mapping) {
    LanproxyClients.openDialog("<h2 data-i18n=\"edit\"></h2>" + mappingForm(mapping) +
      "<div class=\"actions\"><button type=\"button\" id=\"save-mapping\" data-i18n=\"save\"></button>" +
      "<button type=\"button\" class=\"secondary\" id=\"close-dialog\" data-i18n=\"cancel\"></button></div>");
    document.getElementById("close-dialog").addEventListener("click", LanproxyClients.closeDialog);
    document.getElementById("save-mapping").addEventListener("click", async function () {
      const form = readForm(true);
      if (form.error) {
        document.getElementById("dialog-error").textContent = form.error;
        return;
      }
      try {
        await LanproxyApi.request("/mapping/update", {
          clientId: clientId,
          inetPort: form.inetPort,
          name: form.name,
          newInetPort: form.newInetPort,
          lanHost: form.lanHost,
          lanPort: form.lanPort
        });
        LanproxyClients.closeDialog();
        await LanproxyClients.reloadAfterChange();
      } catch (error) {
        document.getElementById("dialog-error").textContent = error.message;
      }
    });
  }

  async function toggle(clientId, inetPort, enabled) {
    if (!enabled && !await LanproxyUi.confirm(t("confirmDisableMapping"))) return;
    try {
      await LanproxyApi.request("/mapping/set-enabled", {
        clientId: clientId,
        inetPort: inetPort,
        enabled: enabled
      });
      await LanproxyClients.reloadAfterChange();
    } catch (error) {
      LanproxyClients.setError(error.message);
    }
  }

  async function remove(clientId, inetPort) {
    if (!await LanproxyUi.confirm(t("confirmDeleteMapping"))) return;
    try {
      await LanproxyApi.request("/mapping/delete", { clientId: clientId, inetPort: inetPort });
      await LanproxyClients.reloadAfterChange();
    } catch (error) {
      LanproxyClients.setError(error.message);
    }
  }

  global.LanproxyMappings = {
    render: render,
    page: function () { return state.page; },
    pageSize: function () { return state.pageSize; }
  };
})(window);
