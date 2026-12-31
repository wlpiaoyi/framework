/**
 * 管理台通用交互：把原生 select 换成毛玻璃下拉，并用页面内对话框替代系统 confirm。
 * 原生 select 仍留在 DOM 中，theme.js / i18n.js 继续读写它的 value。
 */
(function (global) {
  const enhanced = new WeakSet();

  function t(key) {
    return global.LanproxyI18n ? LanproxyI18n.t(key) : key;
  }

  function closeMenus(except) {
    document.querySelectorAll(".fluent-select.open").forEach(function (wrap) {
      if (wrap !== except) setOpen(wrap, false);
    });
  }

  function selectedLabel(select) {
    const option = select.options[select.selectedIndex];
    return option ? option.textContent : "";
  }

  function setOpen(wrap, open) {
    const button = wrap.querySelector(".fluent-select-btn");
    const menu = wrap.querySelector(".fluent-select-menu");
    wrap.classList.toggle("open", open);
    button.setAttribute("aria-expanded", open ? "true" : "false");
    menu.classList.toggle("hidden", !open);
    if (!open) {
      wrap.classList.remove("drop-up");
      return;
    }
    const rect = wrap.getBoundingClientRect();
    const spaceBelow = window.innerHeight - rect.bottom;
    wrap.classList.toggle("drop-up", spaceBelow < 168 && rect.top > spaceBelow);
  }

  function rebuildMenu(select) {
    const wrap = select.closest(".fluent-select");
    if (!wrap) return;
    const button = wrap.querySelector(".fluent-select-btn");
    const menu = wrap.querySelector(".fluent-select-menu");
    button.querySelector(".fluent-select-label").textContent = selectedLabel(select);
    menu.innerHTML = "";
    Array.from(select.options).forEach(function (option, index) {
      const item = document.createElement("button");
      item.type = "button";
      item.className = "fluent-select-option";
      item.setAttribute("role", "option");
      item.setAttribute("aria-selected", option.selected ? "true" : "false");
      item.textContent = option.textContent;
      item.addEventListener("click", function (event) {
        event.preventDefault();
        event.stopPropagation();
        if (select.selectedIndex !== index) {
          select.selectedIndex = index;
          select.dispatchEvent(new Event("change", { bubbles: true }));
        }
        rebuildMenu(select);
        setOpen(wrap, false);
        button.focus();
      });
      menu.appendChild(item);
    });
  }

  function enhance(select) {
    if (!(select instanceof HTMLSelectElement)) return;
    if (enhanced.has(select)) {
      rebuildMenu(select);
      return;
    }
    enhanced.add(select);
    const wrap = document.createElement("div");
    wrap.className = "fluent-select";
    select.parentNode.insertBefore(wrap, select);
    wrap.appendChild(select);
    select.classList.add("fluent-native");
    select.tabIndex = -1;

    const button = document.createElement("button");
    button.type = "button";
    button.className = "fluent-select-btn";
    button.setAttribute("aria-haspopup", "listbox");
    button.setAttribute("aria-expanded", "false");
    const label = document.createElement("span");
    label.className = "fluent-select-label";
    button.appendChild(label);

    const menu = document.createElement("div");
    menu.className = "fluent-select-menu hidden";
    menu.setAttribute("role", "listbox");

    wrap.appendChild(button);
    wrap.appendChild(menu);
    rebuildMenu(select);

    button.addEventListener("click", function (event) {
      event.preventDefault();
      event.stopPropagation();
      const open = !wrap.classList.contains("open");
      closeMenus(wrap);
      rebuildMenu(select);
      setOpen(wrap, open);
    });
    select.addEventListener("change", function () {
      rebuildMenu(select);
    });
  }

  function enhanceAll(root) {
    (root || document).querySelectorAll("select").forEach(enhance);
  }

  /**
   * 页面内确认框。确定返回 true，取消或点遮罩返回 false。
   *
   * @param {string} message 提示正文
   * @returns {Promise<boolean>}
   */
  function confirm(message) {
    return new Promise(function (resolve) {
      const backdrop = document.createElement("div");
      backdrop.className = "dialog-backdrop";
      backdrop.innerHTML =
        "<div class=\"dialog\" role=\"dialog\" aria-modal=\"true\">" +
        "<p></p>" +
        "<div class=\"actions\">" +
        "<button type=\"button\" class=\"confirm-ok\"></button>" +
        "<button type=\"button\" class=\"secondary confirm-cancel\"></button>" +
        "</div></div>";
      backdrop.querySelector("p").textContent = message;
      backdrop.querySelector(".confirm-ok").textContent = t("confirmOk");
      backdrop.querySelector(".confirm-cancel").textContent = t("cancel");
      document.body.appendChild(backdrop);

      function finish(ok) {
        document.removeEventListener("keydown", onKey);
        backdrop.remove();
        resolve(ok);
      }

      function onKey(event) {
        if (event.key === "Escape") finish(false);
      }

      backdrop.querySelector(".confirm-ok").addEventListener("click", function () { finish(true); });
      backdrop.querySelector(".confirm-cancel").addEventListener("click", function () { finish(false); });
      backdrop.addEventListener("click", function (event) {
        if (event.target === backdrop) finish(false);
      });
      document.addEventListener("keydown", onKey);
      backdrop.querySelector(".confirm-ok").focus();
    });
  }

  /**
   * 列表底部分页条。{@code page} 从 1 开始，{@code pageSize} 默认由调用方传入。
   */
  function pagerHtml(page, pageSize, total) {
    const pages = Math.max(1, Math.ceil((Number(total) || 0) / (Number(pageSize) || 15)));
    const current = Math.min(Math.max(1, Number(page) || 1), pages);
    return "<div class=\"pager\">" +
      "<button type=\"button\" class=\"secondary\" data-page-prev" + (current <= 1 ? " disabled" : "") + ">" +
      escapeHtml(t("prevPage")) + "</button>" +
      "<span class=\"muted\">" + escapeHtml(t("pageInfo")
        .replace("{page}", String(current))
        .replace("{pages}", String(pages))
        .replace("{total}", String(total || 0))) + "</span>" +
      "<button type=\"button\" class=\"secondary\" data-page-next" + (current >= pages ? " disabled" : "") + ">" +
      escapeHtml(t("nextPage")) + "</button>" +
      "</div>";
  }

  function escapeHtml(value) {
    return String(value)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function bindPager(root, page, onPage) {
    if (!root) return;
    const prev = root.querySelector("[data-page-prev]");
    const next = root.querySelector("[data-page-next]");
    if (prev) {
      prev.addEventListener("click", function () {
        if (page > 1) onPage(page - 1);
      });
    }
    if (next) {
      next.addEventListener("click", function () {
        onPage(page + 1);
      });
    }
  }

  function bind() {
    enhanceAll();
    document.addEventListener("click", function () { closeMenus(); });
    document.addEventListener("keydown", function (event) {
      if (event.key === "Escape") closeMenus();
    });
    document.addEventListener("lanproxy:lang", function () { enhanceAll(); });
  }

  global.LanproxyUi = {
    bind: bind,
    enhanceAll: enhanceAll,
    confirm: confirm,
    pagerHtml: pagerHtml,
    bindPager: bindPager
  };
})(window);
