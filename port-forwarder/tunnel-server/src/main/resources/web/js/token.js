const params = new URLSearchParams(location.search);
const fromMetrics = params.get("from") === "metrics";
const state = { name: params.get("name") || "", page: 1, pageSize: 15, timer: null, detail: null, issued: null };

function listHref() {
  return fromMetrics ? "/metrics.html" : "/app.html";
}

function detailHref(name) {
  return "/token.html?name=" + encodeURIComponent(name) + (fromMetrics ? "&from=metrics" : "");
}

function applyOrigin() {
  document.querySelector(".back-btn").href = listHref();
  document.querySelectorAll(".nav a").forEach(function (link) {
    const metricsLink = link.getAttribute("href") === "/metrics.html";
    link.classList.toggle("active", fromMetrics ? metricsLink : !metricsLink);
  });
}

function t(key) {
  return TunnelI18n.t(key);
}

function showError(message) {
  document.getElementById("page-error").textContent = message || "";
}

function detailItem(label, valueHtml, wide) {
  return '<div class="detail-item' + (wide ? " wide" : "") + '">' +
    '<div class="detail-label">' + label + "</div>" +
    '<div class="detail-value">' + valueHtml + "</div></div>";
}

function pill(text, on) {
  return '<span class="pill ' + (on ? "pill-on" : "pill-off") + '">' + text + "</span>";
}

function rejectReason(reason) {
  if (reason === "disabled") return t("reasonDisabled");
  if (reason === "changed") return t("reasonChanged");
  return reason ? TunnelUi.escapeHtml(reason) : "-";
}

function showIssued(data) {
  state.issued = data;
  const box = document.getElementById("issued");
  box.hidden = false;
  box.textContent = TunnelUi.format(t("issuedHint"), { token: data.token });
}

async function loadDetail() {
  const data = await TunnelApi.request("/token/detail", { name: state.name });
  state.detail = data;
  document.getElementById("detail").innerHTML =
    '<div class="detail-grid">' +
    detailItem(t("name"), TunnelUi.escapeHtml(data.name)) +
    detailItem(t("enabled"), pill(data.enabled ? t("enabled") : t("disabled"), data.enabled)) +
    detailItem(t("online"), pill(data.online ? t("online") : t("offline"), data.online)) +
    detailItem(t("connectionCount"), String(data.connections)) +
    detailItem(t("up"), TunnelApi.formatBytes(data.upBytes)) +
    detailItem(t("down"), TunnelApi.formatBytes(data.downBytes)) +
    detailItem(t("mask"), TunnelUi.escapeHtml(data.tokenMask), true) +
    detailItem(t("lastAccepted"), TunnelUi.escapeHtml(TunnelApi.formatTime(data.lastAcceptedAt)), true) +
    detailItem(t("lastRejected"), TunnelUi.escapeHtml(TunnelApi.formatTime(data.lastRejectedAt)), true) +
    detailItem(t("rejectReason"), rejectReason(data.lastRejectReason), true) +
    detailItem(t("rejectPeer"), TunnelUi.escapeHtml(data.lastRejectPeer || "-"), true) +
    "</div>";
  document.getElementById("toggle").textContent = data.enabled ? t("disable") : t("enable");
}

async function loadSessions() {
  const data = await TunnelApi.request("/token/sessions", {
    name: state.name,
    page: state.page,
    pageSize: state.pageSize
  });
  state.page = data.page;
  const body = document.getElementById("session-rows");
  body.innerHTML = "";
  for (const item of data.items) {
    const row = document.createElement("tr");
    row.innerHTML =
      "<td>" + TunnelUi.escapeHtml(item.sessionId) + "</td>" +
      "<td>" + TunnelUi.escapeHtml(item.peer) + "</td>" +
      "<td>" + TunnelApi.formatTime(item.startedAt) + "</td>" +
      "<td>" + TunnelApi.formatDuration(item.durationMs) + "</td>" +
      "<td>" + TunnelUi.escapeHtml(item.target || "-") + "</td>" +
      "<td>" + TunnelApi.formatBytes(item.upBytes) + "</td>" +
      "<td>" + TunnelApi.formatBytes(item.downBytes) + "</td>";
    body.append(row);
  }
  document.getElementById("page-info").textContent = TunnelUi.format(t("pageInfo"), { page: data.page, total: data.total });
}

async function refresh() {
  showError("");
  if (!state.name) {
    showError(t("missingName"));
    return;
  }
  await loadDetail();
  await loadSessions();
}

function schedule() {
  clearInterval(state.timer);
  if (document.getElementById("auto-refresh").checked) {
    state.timer = setInterval(() => refresh().catch((error) => showError(error.message)), 5000);
  }
}

document.getElementById("rename").addEventListener("click", async () => {
  try {
    const newName = document.getElementById("new-name").value.trim();
    await TunnelApi.request("/token/update", { name: state.name, newName });
    state.name = newName;
    history.replaceState(null, "", detailHref(newName));
    await refresh();
  } catch (error) {
    showError(error.message);
  }
});
document.getElementById("toggle").addEventListener("click", async () => {
  try {
    await TunnelApi.request("/token/set-enabled", { name: state.name, enabled: !state.detail.enabled });
    await refresh();
  } catch (error) {
    showError(error.message);
  }
});
document.getElementById("reissue").addEventListener("click", async () => {
  if (!await TunnelUi.confirm(TunnelUi.format(t("confirmReissue"), { name: state.name }))) return;
  try {
    const data = await TunnelApi.request("/token/reissue", { name: state.name });
    showIssued(data);
    await refresh();
  } catch (error) {
    showError(error.message);
  }
});
document.getElementById("remove").addEventListener("click", async () => {
  if (!await TunnelUi.confirm(TunnelUi.format(t("confirmDelete"), { name: state.name }))) return;
  try {
    await TunnelApi.request("/token/delete", { name: state.name });
    location.href = listHref();
  } catch (error) {
    showError(error.message);
  }
});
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
document.addEventListener("tunnel:lang", () => {
  if (state.issued) showIssued(state.issued);
  refresh().catch((error) => showError(error.message));
});

applyOrigin();
TunnelUi.bootChrome()
  .then(() => refresh())
  .catch((error) => showError(error.message));
schedule();
