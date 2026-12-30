/**
 * 登录页交互。已登录时直接进入管理台；登录成功后跳转 /app.html。
 * 会话令牌只存在 Cookie 中，页面脚本不读取、不保存密码。
 */
(function () {
  const form = document.getElementById("login-form");
  const errorNode = document.getElementById("login-error");

  async function boot() {
    LanproxyI18n.bindSwitcher();
    LanproxyTheme.bindSwitcher();
    await LanproxyI18n.load(LanproxyI18n.detectLanguage());
    LanproxyUi.bind();
    try {
      await LanproxyApi.request("/client/list", {});
      location.href = "/app.html";
    } catch (error) {
      // 未登录时留在登录页。
    }
  }

  form.addEventListener("submit", async function (event) {
    event.preventDefault();
    errorNode.textContent = "";
    const username = document.getElementById("username").value.trim();
    const password = document.getElementById("password").value;
    try {
      await LanproxyApi.request("/login", { username: username, password: password });
      location.href = "/app.html";
    } catch (error) {
      errorNode.textContent = error.message || LanproxyI18n.t("loginFailed");
    }
  });

  document.addEventListener("lanproxy:lang", function () {
    errorNode.textContent = "";
  });

  boot();
})();
