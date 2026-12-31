const form = document.getElementById("login-form");
const errorBox = document.getElementById("login-error");

form.addEventListener("submit", async (event) => {
  event.preventDefault();
  errorBox.textContent = "";
  try {
    await TunnelApi.request("/login", {
      username: document.getElementById("username").value,
      password: document.getElementById("password").value
    });
    location.href = "/app.html";
  } catch (error) {
    errorBox.textContent = error.message || TunnelI18n.t("loginFailed");
  }
});

document.addEventListener("tunnel:lang", function () {
  errorBox.textContent = "";
});

TunnelUi.bootChrome().catch(function (error) {
  errorBox.textContent = error.message;
});
