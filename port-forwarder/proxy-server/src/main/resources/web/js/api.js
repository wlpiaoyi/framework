/**
 * 管理接口调用封装。
 * 固定使用 POST + JSON，并带上同源 Cookie。业务码 40100 时回到登录页。
 */
(function (global) {
  async function request(path, body) {
    const response = await fetch(path, {
      method: "POST",
      credentials: "same-origin",
      headers: { "Content-Type": "application/json; charset=utf-8" },
      body: JSON.stringify(body || {})
    });
    let payload;
    try {
      payload = await response.json();
    } catch (error) {
      throw new Error("invalid response");
    }
    if (payload.code === 40100) {
      if (!location.pathname.endsWith("/") && !location.pathname.endsWith("/index.html")) {
        location.href = "/";
      }
      const error = new Error(payload.message || "unauthorized");
      error.code = 40100;
      throw error;
    }
    if (payload.code !== 20000) {
      const error = new Error(payload.message || "request failed");
      error.code = payload.code;
      throw error;
    }
    return payload.data;
  }

  global.LanproxyApi = { request };
})(window);
