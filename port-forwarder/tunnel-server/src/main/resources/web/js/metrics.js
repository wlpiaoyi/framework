const state = {
  tab: "traffic",
  page: 1,
  pageSize: 15,
  keyword: "",
  handshakePage: 1,
  handshakeKeyword: "",
  timer: null
};

function t(key) {
  return TunnelI18n.t(key);
}

function showError(message) {
  document.getElementById("page-error").textContent = message || "";
}

function occupancyValue(used, limit) {
  return String(used || 0) + " / " + String(limit || 0);
}

function renderOccupancy(targetId, occupancy) {
  const board = document.getElementById(targetId);
  const data = occupancy || {};
  const items = [
    ["handshakeSlots", occupancyValue(data.handshakeUsed, data.handshakeLimit)],
    ["sessionSlots", occupancyValue(data.sessionUsed, data.sessionLimit)],
    ["rejectedHandshakes", String(data.rejectedHandshakes || 0)],
    ["rejectedSessions", String(data.rejectedSessions || 0)],
    ["collectedAt", TunnelApi.formatTime(data.timestamp)]
  ];
  board.innerHTML = items.map((item) =>
    "<div class=\"detail-item\"><div class=\"detail-label\">" + TunnelUi.escapeHtml(t(item[0])) +
    "</div><div class=\"detail-value\">" + TunnelUi.escapeHtml(item[1]) + "</div></div>"
  ).join("");
}

function outcomeText(outcome) {
  const key = "outcome_" + String(outcome || "").replace(/-/g, "_");
  const label = t(key);
  return label === key ? (outcome || "-") : label;
}

function selectTab(tab) {
  state.tab = tab;
  const traffic = tab === "traffic";
  document.getElementById("tab-traffic").classList.toggle("active", traffic);
  document.getElementById("tab-handshake").classList.toggle("active", !traffic);
  document.getElementById("tab-traffic").setAttribute("aria-selected", traffic ? "true" : "false");
  document.getElementById("tab-handshake").setAttribute("aria-selected", traffic ? "false" : "true");
  document.getElementById("panel-traffic").classList.toggle("hidden", !traffic);
  document.getElementById("panel-handshake").classList.toggle("hidden", traffic);
  schedule();
  loadActive().catch((error) => showError(error.message));
}

async function loadMetrics() {
  const data = await TunnelApi.request("/metrics/get", {
    keyword: state.keyword,
    page: state.page,
    pageSize: state.pageSize
  });
  state.page = data.page;
  renderOccupancy("traffic-occupancy", data.occupancy);
  const body = document.getElementById("metric-rows");
  body.innerHTML = "";
  for (const item of data.items) {
    const row = document.createElement("tr");
    row.innerHTML =
      "<td><a href=\"/token.html?name=" + encodeURIComponent(item.name) + "&from=metrics\">" + TunnelUi.escapeHtml(item.name) + "</a></td>" +
      "<td>" + (item.enabled ? t("enabled") : t("disabled")) + "</td>" +
      "<td>" + item.connections + "</td>" +
      "<td>" + TunnelApi.formatBytes(item.upBytes) + "</td>" +
      "<td>" + TunnelApi.formatBytes(item.downBytes) + "</td>" +
      "<td>" + TunnelApi.formatTime(item.timestamp) + "</td>" +
      "<td class=\"row-actions\"></td>";
    const button = document.createElement("button");
    button.type = "button";
    button.className = "danger";
    button.textContent = t("reset");
    button.addEventListener("click", () => reset(item.name));
    row.lastElementChild.append(button);
    body.append(row);
  }
  document.getElementById("page-info").textContent = TunnelUi.format(t("pageInfo"), { page: data.page, total: data.total });
}

async function loadHandshakes() {
  const data = await TunnelApi.request("/handshake/list", {
    keyword: state.handshakeKeyword,
    page: state.handshakePage,
    pageSize: state.pageSize
  });
  state.handshakePage = data.page;
  renderOccupancy("handshake-occupancy", data.occupancy);
  const body = document.getElementById("handshake-rows");
  body.innerHTML = "";
  for (const item of data.items) {
    const row = document.createElement("tr");
    row.innerHTML =
      "<td>" + TunnelApi.formatTime(item.finishedAt) + "</td>" +
      "<td>" + TunnelUi.escapeHtml(item.peer || "-") + "</td>" +
      "<td>" + item.clientId + "</td>" +
      "<td>" + TunnelUi.escapeHtml(outcomeText(item.outcome)) + "</td>" +
      "<td>" + TunnelApi.formatDuration(item.durationMs) + "</td>" +
      "<td>" + occupancyValue(item.handshakeUsed, item.handshakeLimit) + "</td>" +
      "<td>" + occupancyValue(item.sessionUsed, item.sessionLimit) + "</td>";
    body.append(row);
  }
  document.getElementById("handshake-page-info").textContent =
    TunnelUi.format(t("pageInfo"), { page: data.page, total: data.total });
}

async function loadActive() {
  showError("");
  if (state.tab === "handshake") await loadHandshakes();
  else await loadMetrics();
}

async function reset(name) {
  if (!await TunnelUi.confirm(TunnelUi.format(t("confirmReset"), { name: name }))) return;
  try {
    await TunnelApi.request("/metrics/reset", { name });
    await loadMetrics();
  } catch (error) {
    showError(error.message);
  }
}

function autoRefreshEnabled() {
  const box = state.tab === "handshake"
    ? document.getElementById("handshake-auto-refresh")
    : document.getElementById("auto-refresh");
  return box.checked;
}

function schedule() {
  clearInterval(state.timer);
  if (autoRefreshEnabled()) {
    state.timer = setInterval(() => loadActive().catch((error) => showError(error.message)), 5000);
  }
}

document.getElementById("tab-traffic").addEventListener("click", () => selectTab("traffic"));
document.getElementById("tab-handshake").addEventListener("click", () => selectTab("handshake"));
document.getElementById("search").addEventListener("click", () => {
  state.keyword = document.getElementById("keyword").value.trim();
  state.page = 1;
  loadMetrics().catch((error) => showError(error.message));
});
document.getElementById("handshake-search").addEventListener("click", () => {
  state.handshakeKeyword = document.getElementById("handshake-keyword").value.trim();
  state.handshakePage = 1;
  loadHandshakes().catch((error) => showError(error.message));
});
document.getElementById("refresh").addEventListener("click", () => loadMetrics().catch((error) => showError(error.message)));
document.getElementById("handshake-refresh").addEventListener("click", () => loadHandshakes().catch((error) => showError(error.message)));
document.getElementById("prev").addEventListener("click", () => {
  state.page = Math.max(1, state.page - 1);
  loadMetrics().catch((error) => showError(error.message));
});
document.getElementById("next").addEventListener("click", () => {
  state.page += 1;
  loadMetrics().catch((error) => showError(error.message));
});
document.getElementById("handshake-prev").addEventListener("click", () => {
  state.handshakePage = Math.max(1, state.handshakePage - 1);
  loadHandshakes().catch((error) => showError(error.message));
});
document.getElementById("handshake-next").addEventListener("click", () => {
  state.handshakePage += 1;
  loadHandshakes().catch((error) => showError(error.message));
});
document.getElementById("auto-refresh").addEventListener("change", schedule);
document.getElementById("handshake-auto-refresh").addEventListener("change", schedule);
document.getElementById("logout").addEventListener("click", () => TunnelApi.logout().catch((error) => showError(error.message)));
document.addEventListener("tunnel:lang", () => loadActive().catch((error) => showError(error.message)));

TunnelUi.bootChrome()
  .then(() => loadActive())
  .catch((error) => showError(error.message));
schedule();
