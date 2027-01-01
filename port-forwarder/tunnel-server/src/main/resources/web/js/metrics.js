const state = { page: 1, pageSize: 15, keyword: "", timer: null };

function t(key) {
  return TunnelI18n.t(key);
}

function showError(message) {
  document.getElementById("page-error").textContent = message || "";
}

async function loadMetrics() {
  showError("");
  const data = await TunnelApi.request("/metrics/get", {
    keyword: state.keyword,
    page: state.page,
    pageSize: state.pageSize
  });
  state.page = data.page;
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

async function reset(name) {
  if (!await TunnelUi.confirm(TunnelUi.format(t("confirmReset"), { name: name }))) return;
  try {
    await TunnelApi.request("/metrics/reset", { name });
    await loadMetrics();
  } catch (error) {
    showError(error.message);
  }
}

function schedule() {
  clearInterval(state.timer);
  if (document.getElementById("auto-refresh").checked) {
    state.timer = setInterval(() => loadMetrics().catch((error) => showError(error.message)), 5000);
  }
}

document.getElementById("search").addEventListener("click", () => {
  state.keyword = document.getElementById("keyword").value.trim();
  state.page = 1;
  loadMetrics().catch((error) => showError(error.message));
});
document.getElementById("refresh").addEventListener("click", () => loadMetrics().catch((error) => showError(error.message)));
document.getElementById("prev").addEventListener("click", () => {
  state.page = Math.max(1, state.page - 1);
  loadMetrics().catch((error) => showError(error.message));
});
document.getElementById("next").addEventListener("click", () => {
  state.page += 1;
  loadMetrics().catch((error) => showError(error.message));
});
document.getElementById("auto-refresh").addEventListener("change", schedule);
document.getElementById("logout").addEventListener("click", () => TunnelApi.logout().catch((error) => showError(error.message)));
document.addEventListener("tunnel:lang", () => loadMetrics().catch((error) => showError(error.message)));

TunnelUi.bootChrome()
  .then(() => loadMetrics())
  .catch((error) => showError(error.message));
schedule();
