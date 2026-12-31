const state = { page: 1, pageSize: 15, keyword: "", timer: null, issued: null };

function t(key) {
  return TunnelI18n.t(key);
}

function showError(message) {
  document.getElementById("page-error").textContent = message || "";
}

function showIssued(data) {
  state.issued = data;
  const box = document.getElementById("issued");
  box.hidden = false;
  box.textContent = TunnelUi.format(t("issuedHint"), { token: data.token });
}

function pageInfo(page, total) {
  return TunnelUi.format(t("pageInfo"), { page: page, total: total });
}

async function loadList() {
  showError("");
  const data = await TunnelApi.request("/token/list", {
    keyword: state.keyword,
    page: state.page,
    pageSize: state.pageSize
  });
  state.page = data.page;
  const body = document.getElementById("token-rows");
  body.innerHTML = "";
  for (const item of data.items) {
    const row = document.createElement("tr");
    row.innerHTML =
      "<td><a href=\"/token.html?name=" + encodeURIComponent(item.name) + "\">" + TunnelUi.escapeHtml(item.name) + "</a></td>" +
      "<td>" + (item.enabled ? t("enabled") : t("disabled")) + "</td>" +
      "<td class=\"" + (item.online ? "badge-on" : "badge-off") + "\">" + (item.online ? t("online") : t("offline")) + "</td>" +
      "<td>" + item.connections + "</td>" +
      "<td>" + TunnelApi.formatBytes(item.upBytes) + "</td>" +
      "<td>" + TunnelApi.formatBytes(item.downBytes) + "</td>" +
      "<td>" + TunnelUi.escapeHtml(item.tokenMask) + "</td>" +
      "<td class=\"row-actions\"></td>";
    const actions = row.lastElementChild;
    actions.append(
      actionButton(item.enabled ? t("disable") : t("enable"), () => toggle(item)),
      actionButton(t("reissue"), () => reissue(item.name)),
      actionButton(t("delete"), () => remove(item.name), true)
    );
    body.append(row);
  }
  document.getElementById("page-info").textContent = pageInfo(data.page, data.total);
}

async function loadUnmatched() {
  const data = await TunnelApi.request("/token/unmatched", {});
  document.getElementById("unmatched").removeAttribute("data-i18n");
  document.getElementById("unmatched").textContent = TunnelUi.format(t("unmatchedInfo"), {
    count: data.count,
    time: TunnelApi.formatTime(data.lastRejectedAt),
    reason: data.lastRejectReason || "-",
    peer: data.lastRejectPeer || "-"
  });
}

function actionButton(label, handler, danger) {
  const button = document.createElement("button");
  button.type = "button";
  button.textContent = label;
  if (danger) button.className = "danger";
  else button.className = "secondary";
  button.addEventListener("click", handler);
  return button;
}

async function toggle(item) {
  try {
    await TunnelApi.request("/token/set-enabled", { name: item.name, enabled: !item.enabled });
    await refresh();
  } catch (error) {
    showError(error.message);
  }
}

async function reissue(name) {
  if (!await TunnelUi.confirm(TunnelUi.format(t("confirmReissue"), { name: name }))) return;
  try {
    const data = await TunnelApi.request("/token/reissue", { name });
    showIssued(data);
    await refresh();
  } catch (error) {
    showError(error.message);
  }
}

async function remove(name) {
  if (!await TunnelUi.confirm(TunnelUi.format(t("confirmDelete"), { name: name }))) return;
  try {
    await TunnelApi.request("/token/delete", { name });
    await refresh();
  } catch (error) {
    showError(error.message);
  }
}

async function refresh() {
  await loadList();
  await loadUnmatched();
}

function schedule() {
  clearInterval(state.timer);
  if (document.getElementById("auto-refresh").checked) {
    state.timer = setInterval(() => refresh().catch((error) => showError(error.message)), 5000);
  }
}

document.getElementById("search").addEventListener("click", () => {
  state.keyword = document.getElementById("keyword").value.trim();
  state.page = 1;
  refresh().catch((error) => showError(error.message));
});
document.getElementById("refresh").addEventListener("click", () => refresh().catch((error) => showError(error.message)));
document.getElementById("prev").addEventListener("click", () => {
  state.page = Math.max(1, state.page - 1);
  refresh().catch((error) => showError(error.message));
});
document.getElementById("next").addEventListener("click", () => {
  state.page += 1;
  refresh().catch((error) => showError(error.message));
});
document.getElementById("auto-refresh").addEventListener("change", schedule);
document.getElementById("logout").addEventListener("click", () => TunnelApi.logout().catch((error) => showError(error.message)));
document.getElementById("create-open").addEventListener("click", () => document.getElementById("create-dialog").showModal());
document.getElementById("create-cancel").addEventListener("click", () => document.getElementById("create-dialog").close());
document.getElementById("create-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const errorBox = document.getElementById("create-error");
  errorBox.textContent = "";
  const tokenText = document.getElementById("create-token").value.trim();
  const body = {
    name: document.getElementById("create-name").value,
    enabled: document.getElementById("create-enabled").checked
  };
  if (tokenText) body.token = tokenText;
  try {
    const data = await TunnelApi.request("/token/create", body);
    document.getElementById("create-dialog").close();
    showIssued(data);
    await refresh();
  } catch (error) {
    errorBox.textContent = error.message;
  }
});
document.addEventListener("tunnel:lang", () => {
  if (state.issued) showIssued(state.issued);
  refresh().catch((error) => showError(error.message));
});

TunnelUi.bootChrome()
  .then(() => refresh())
  .catch((error) => showError(error.message));
schedule();
