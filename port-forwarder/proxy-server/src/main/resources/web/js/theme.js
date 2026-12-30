/**
 * 管理台主题。默认跟随系统深浅色；用户可改成浅色或深色。
 * 选择保存在 Cookie lanproxy-theme 中。没有 Cookie 或值非法时按跟随系统处理。
 * 本脚本放在 head 中同步执行，避免页面先闪一下再切主题。
 */
(function (global) {
  const COOKIE_NAME = "lanproxy-theme";
  const COOKIE_MAX_AGE = 365 * 24 * 60 * 60;
  const media = window.matchMedia("(prefers-color-scheme: dark)");

  function readCookie(name) {
    const prefix = name + "=";
    const parts = document.cookie ? document.cookie.split(";") : [];
    for (let i = 0; i < parts.length; i++) {
      const item = parts[i].trim();
      if (item.indexOf(prefix) === 0) {
        try {
          return decodeURIComponent(item.substring(prefix.length));
        } catch (error) {
          return "";
        }
      }
    }
    return "";
  }

  function writeCookie(name, value) {
    document.cookie = name + "=" + encodeURIComponent(value)
      + "; Path=/; Max-Age=" + COOKIE_MAX_AGE
      + "; SameSite=Lax";
  }

  function savedMode() {
    const saved = readCookie(COOKIE_NAME);
    return saved === "light" || saved === "dark" || saved === "system" ? saved : "system";
  }

  function resolvedTheme(mode) {
    if (mode === "light" || mode === "dark") return mode;
    return media.matches ? "dark" : "light";
  }

  function apply(mode) {
    const next = mode === "light" || mode === "dark" || mode === "system" ? mode : "system";
    writeCookie(COOKIE_NAME, next);
    document.documentElement.setAttribute("data-theme", resolvedTheme(next));
    const switcher = document.getElementById("theme-select");
    if (switcher) switcher.value = next;
  }

  function bindSwitcher() {
    const switcher = document.getElementById("theme-select");
    if (!switcher) return;
    switcher.value = savedMode();
    switcher.addEventListener("change", function () {
      apply(switcher.value);
    });
  }

  media.addEventListener("change", function () {
    if (savedMode() === "system") apply("system");
  });

  apply(savedMode());

  global.LanproxyTheme = {
    bindSwitcher: bindSwitcher,
    apply: apply,
    current: savedMode
  };
})(window);
