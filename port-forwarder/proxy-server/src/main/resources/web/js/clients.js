/**
 * 客户端列表、新增、改名、删除和重发 token。
 * 新增或重发成功后，明文 token 只在对话框里展示一次，关闭后页面不再保存。
 */
(function (global) {
  const state = {
    clients: [],
    currentClientId: null
  };

  function t(key) {
    return LanproxyI18n.t(key);
  }

  function setError(message) {
    document.getElementById("page-error").textContent = message || "";
  }

  function escapeHtml(value) {
    return String(value)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function randomClientId() {
    const bytes = new Uint8Array(6);
    crypto.getRandomValues(bytes);
    return "c-" + Array.from(bytes, function (item) {
      return item.toString(16).padStart(2, "0");
    }).join("");
  }

  function validClientId(value) {
    return /^[A-Za-z0-9-]{1,64}$/.test(value);
  }

  function validName(value) {
    return value.length >= 1 && value.length <= 64;
  }

  function openDialog(html) {
    document.getElementById("dialog").innerHTML = html;
    document.getElementById("dialog-backdrop").classList.remove("hidden");
    LanproxyI18n.apply(document.getElementById("dialog"));
  }

  function closeDialog() {
    document.getElementById("dialog-backdrop").classList.add("hidden");
    document.getElementById("dialog").innerHTML = "";
  }

  function showToken(clientId, token) {
    openDialog(
      "<h2>" + escapeHtml(clientId) + "</h2>" +
      "<p data-i18n=\"tokenOnce\"></p>" +
      "<div class=\"token-box\" id=\"token-value\">" + escapeHtml(token) + "</div>" +
      "<div class=\"actions\">" +
      "<button type=\"button\" id=\"copy-token\" data-i18n=\"copy\"></button>" +
      "<button type=\"button\" class=\"secondary\" id=\"close-dialog\" data-i18n=\"close\"></button>" +
      "</div>"
    );
    document.getElementById("copy-token").addEventListener("click", async function () {
      try {
        await navigator.clipboard.writeText(token);
        this.textContent = t("copied");
      } catch (error) {
        const range = document.createRange();
        range.selectNodeContents(document.getElementById("token-value"));
        const selection = window.getSelection();
        selection.removeAllRanges();
        selection.addRange(range);
      }
    });
    document.getElementById("close-dialog").addEventListener("click", closeDialog);
  }

  function renderList() {
    const root = document.getElementById("client-table");
    if (!state.clients.length) {
      root.innerHTML = "<p class=\"muted\">" + escapeHtml(t("emptyClients")) + "</p>";
      return;
    }
    const rows = state.clients.map(function (client) {
      const online = client.status === 1;
      return "<tr>" +
        "<td>" + escapeHtml(client.name) + "<div class=\"muted\">" + escapeHtml(client.clientId) + "</div></td>" +
        "<td class=\"" + (online ? "status-online" : "status-offline") + "\">" + escapeHtml(online ? t("online") : t("offline")) + "</td>" +
        "<td>" + escapeHtml(client.mappingCount) + "</td>" +
        "<td class=\"actions\">" +
        "<button type=\"button\" data-open=\"" + escapeHtml(client.clientId) + "\">" + escapeHtml(t("open")) + "</button>" +
        "<button type=\"button\" class=\"secondary\" data-rename=\"" + escapeHtml(client.clientId) + "\">" + escapeHtml(t("rename")) + "</button>" +
        "<button type=\"button\" class=\"secondary\" data-reissue=\"" + escapeHtml(client.clientId) + "\">" + escapeHtml(t("reissue")) + "</button>" +
        "<button type=\"button\" class=\"danger\" data-delete=\"" + escapeHtml(client.clientId) + "\">" + escapeHtml(t("delete")) + "</button>" +
        "</td></tr>";
    }).join("");
    root.innerHTML = "<table><thead><tr>" +
      "<th>" + escapeHtml(t("name")) + "</th>" +
      "<th>" + escapeHtml(t("status")) + "</th>" +
      "<th>" + escapeHtml(t("mappingCount")) + "</th>" +
      "<th>" + escapeHtml(t("actions")) + "</th>" +
      "</tr></thead><tbody>" + rows + "</tbody></table>";
  }

  async function refresh() {
    setError("");
    state.clients = await LanproxyApi.request("/client/list", {});
    renderList();
    if (state.currentClientId) {
      await openClient(state.currentClientId);
    }
  }

  async function openClient(clientId) {
    state.currentClientId = clientId;
    const detail = await LanproxyApi.request("/client/detail", { clientId: clientId });
    LanproxyMappings.render(detail);
  }

  function showCreate() {
    openDialog(
      "<h2 data-i18n=\"addClient\"></h2>" +
      "<label data-i18n=\"clientId\"></label>" +
      "<div class=\"row\"><input id=\"create-client-id\"><button type=\"button\" class=\"secondary\" id=\"generate-id\" data-i18n=\"generateId\"></button></div>" +
      "<label data-i18n=\"name\"></label><input id=\"create-client-name\">" +
      "<p class=\"error\" id=\"dialog-error\"></p>" +
      "<div class=\"actions\"><button type=\"button\" id=\"save-client\" data-i18n=\"save\"></button>" +
      "<button type=\"button\" class=\"secondary\" id=\"close-dialog\" data-i18n=\"cancel\"></button></div>"
    );
    document.getElementById("generate-id").addEventListener("click", function () {
      document.getElementById("create-client-id").value = randomClientId();
    });
    document.getElementById("close-dialog").addEventListener("click", closeDialog);
    document.getElementById("save-client").addEventListener("click", async function () {
      const clientId = document.getElementById("create-client-id").value.trim();
      const name = document.getElementById("create-client-name").value.trim();
      const errorNode = document.getElementById("dialog-error");
      if (!validClientId(clientId)) {
        errorNode.textContent = t("invalidClientId");
        return;
      }
      if (!validName(name)) {
        errorNode.textContent = t("invalidName");
        return;
      }
      try {
        const data = await LanproxyApi.request("/client/create", { clientId: clientId, name: name });
        closeDialog();
        await refresh();
        showToken(data.clientId, data.token);
      } catch (error) {
        errorNode.textContent = error.message;
      }
    });
  }

  function showRename(clientId) {
    const client = state.clients.find(function (item) { return item.clientId === clientId; });
    openDialog(
      "<h2 data-i18n=\"rename\"></h2>" +
      "<p class=\"muted\">" + escapeHtml(clientId) + "</p>" +
      "<label data-i18n=\"name\"></label><input id=\"rename-client-name\" value=\"" + escapeHtml(client ? client.name : "") + "\">" +
      "<p class=\"error\" id=\"dialog-error\"></p>" +
      "<div class=\"actions\"><button type=\"button\" id=\"save-rename\" data-i18n=\"save\"></button>" +
      "<button type=\"button\" class=\"secondary\" id=\"close-dialog\" data-i18n=\"cancel\"></button></div>"
    );
    document.getElementById("close-dialog").addEventListener("click", closeDialog);
    document.getElementById("save-rename").addEventListener("click", async function () {
      const name = document.getElementById("rename-client-name").value.trim();
      if (!validName(name)) {
        document.getElementById("dialog-error").textContent = t("invalidName");
        return;
      }
      try {
        await LanproxyApi.request("/client/update", { clientId: clientId, name: name });
        closeDialog();
        await refresh();
      } catch (error) {
        document.getElementById("dialog-error").textContent = error.message;
      }
    });
  }

  async function reissue(clientId) {
    if (!confirm(t("confirmReissue"))) return;
    try {
      const data = await LanproxyApi.request("/client/reissue-token", { clientId: clientId });
      await refresh();
      showToken(data.clientId, data.token);
    } catch (error) {
      setError(error.message);
    }
  }

  async function remove(clientId) {
    if (!confirm(t("confirmDeleteClient"))) return;
    try {
      await LanproxyApi.request("/client/delete", { clientId: clientId });
      if (state.currentClientId === clientId) {
        state.currentClientId = null;
        document.getElementById("client-detail").classList.add("hidden");
        document.getElementById("client-detail").innerHTML = "";
      }
      await refresh();
    } catch (error) {
      setError(error.message);
    }
  }

  function bind() {
    document.getElementById("refresh-clients").addEventListener("click", function () {
      refresh().catch(function (error) { setError(error.message); });
    });
    document.getElementById("show-create-client").addEventListener("click", showCreate);
    document.getElementById("client-table").addEventListener("click", function (event) {
      const target = event.target;
      if (!(target instanceof HTMLElement)) return;
      if (target.dataset.open) openClient(target.dataset.open).catch(function (error) { setError(error.message); });
      if (target.dataset.rename) showRename(target.dataset.rename);
      if (target.dataset.reissue) reissue(target.dataset.reissue);
      if (target.dataset.delete) remove(target.dataset.delete);
    });
    document.addEventListener("lanproxy:lang", function () {
      renderList();
      if (state.currentClientId) {
        openClient(state.currentClientId).catch(function (error) { setError(error.message); });
      }
    });
  }

  global.LanproxyClients = {
    bind: bind,
    refresh: refresh,
    openClient: openClient,
    currentClientId: function () { return state.currentClientId; },
    setError: setError,
    closeDialog: closeDialog,
    openDialog: openDialog,
    escapeHtml: escapeHtml
  };
})(window);
