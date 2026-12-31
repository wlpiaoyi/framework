/**
 * 统计页。字节数按 B / KB / MB 展示；清零接口只重置流量计数，当前连接数保持不变。
 */
(function (global) {
  const PAGE_SIZE = 15;
  let rows = [];
  let page = 1;
  let pageSize = PAGE_SIZE;
  let total = 0;

  function t(key) {
    return LanproxyI18n.t(key);
  }

  function formatBytes(value) {
    const number = Number(value) || 0;
    if (number < 1024) return number + " B";
    if (number < 1024 * 1024) return (number / 1024).toFixed(1) + " KB";
    return (number / (1024 * 1024)).toFixed(1) + " MB";
  }

  function formatTime(value) {
    const date = new Date(Number(value) || 0);
    return isNaN(date.getTime()) ? "-" : date.toLocaleString();
  }

  function render() {
    const root = document.getElementById("metrics-table");
    if (!total) {
      root.innerHTML = "<p class=\"muted\">" + LanproxyClients.escapeHtml(t("emptyMetrics")) + "</p>";
      return;
    }
    const body = rows.map(function (row) {
      return "<tr>" +
        "<td>" + LanproxyClients.escapeHtml(row.port) + "</td>" +
        "<td>" + LanproxyClients.escapeHtml(row.clientId) + "</td>" +
        "<td>" + LanproxyClients.escapeHtml(formatBytes(row.readBytes)) + "</td>" +
        "<td>" + LanproxyClients.escapeHtml(formatBytes(row.wroteBytes)) + "</td>" +
        "<td>" + LanproxyClients.escapeHtml(row.readMsgs) + "</td>" +
        "<td>" + LanproxyClients.escapeHtml(row.wroteMsgs) + "</td>" +
        "<td>" + LanproxyClients.escapeHtml(row.channels) + "</td>" +
        "<td>" + LanproxyClients.escapeHtml(formatTime(row.timestamp)) + "</td>" +
        "</tr>";
    }).join("");
    root.innerHTML = "<div class=\"table-scroll\"><table><thead><tr>" +
      "<th>" + LanproxyClients.escapeHtml(t("port")) + "</th>" +
      "<th>" + LanproxyClients.escapeHtml(t("clientId")) + "</th>" +
      "<th>" + LanproxyClients.escapeHtml(t("readBytes")) + "</th>" +
      "<th>" + LanproxyClients.escapeHtml(t("wroteBytes")) + "</th>" +
      "<th>" + LanproxyClients.escapeHtml(t("readMsgs")) + "</th>" +
      "<th>" + LanproxyClients.escapeHtml(t("wroteMsgs")) + "</th>" +
      "<th>" + LanproxyClients.escapeHtml(t("channels")) + "</th>" +
      "<th>" + LanproxyClients.escapeHtml(t("timestamp")) + "</th>" +
      "</tr></thead><tbody>" + body + "</tbody></table></div>" +
      LanproxyUi.pagerHtml(page, pageSize, total);
    LanproxyUi.bindPager(root, page, function (nextPage) {
      page = nextPage;
      load(false).catch(function (error) { LanproxyClients.setError(error.message); });
    });
  }

  async function load(reset) {
    LanproxyClients.setError("");
    const data = await LanproxyApi.request(reset ? "/metrics/getandreset" : "/metrics/get", {
      page: page,
      pageSize: pageSize
    });
    rows = data.items || [];
    page = data.page || 1;
    pageSize = data.pageSize || PAGE_SIZE;
    total = data.total || 0;
    render();
  }

  function bind() {
    document.getElementById("refresh-metrics").addEventListener("click", function () {
      load(false).catch(function (error) { LanproxyClients.setError(error.message); });
    });
    document.getElementById("reset-metrics").addEventListener("click", function () {
      load(true).catch(function (error) { LanproxyClients.setError(error.message); });
    });
    document.addEventListener("lanproxy:lang", render);
  }

  global.LanproxyMetrics = { bind: bind, load: load };
})(window);
