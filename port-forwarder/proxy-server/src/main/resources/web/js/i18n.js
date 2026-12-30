/**
 * 按本地保存的语言、浏览器语言选择中文或英文。
 * 没有匹配时默认英文。页面上的语言开关会写入 localStorage。
 */
(function (global) {
  const STORAGE_KEY = "lanproxy-lang";
  let messages = {};
  let current = "en";

  function detectLanguage() {
    const saved = localStorage.getItem(STORAGE_KEY);
    if (saved === "zh-CN" || saved === "en") return saved;
    const language = (navigator.language || "en").toLowerCase();
    return language.startsWith("zh") ? "zh-CN" : "en";
  }

  async function load(lang) {
    current = lang === "zh-CN" ? "zh-CN" : "en";
    localStorage.setItem(STORAGE_KEY, current);
    const response = await fetch("/i18n/" + current + ".json", { credentials: "same-origin" });
    messages = await response.json();
    document.documentElement.lang = current === "zh-CN" ? "zh-CN" : "en";
    apply();
    const switcher = document.getElementById("lang-select");
    if (switcher) switcher.value = current;
  }

  function t(key) {
    return messages[key] || key;
  }

  function apply(root) {
    const scope = root || document;
    scope.querySelectorAll("[data-i18n]").forEach(function (node) {
      node.textContent = t(node.getAttribute("data-i18n"));
    });
    scope.querySelectorAll("[data-i18n-placeholder]").forEach(function (node) {
      node.setAttribute("placeholder", t(node.getAttribute("data-i18n-placeholder")));
    });
    document.title = t(document.body.getAttribute("data-title-key") || "appTitle");
  }

  function bindSwitcher() {
    const switcher = document.getElementById("lang-select");
    if (!switcher) return;
    switcher.addEventListener("change", function () {
      load(switcher.value).then(function () {
        document.dispatchEvent(new CustomEvent("lanproxy:lang"));
      });
    });
  }

  global.LanproxyI18n = {
    detectLanguage: detectLanguage,
    load: load,
    t: t,
    apply: apply,
    bindSwitcher: bindSwitcher,
    current: function () { return current; }
  };
})(window);
