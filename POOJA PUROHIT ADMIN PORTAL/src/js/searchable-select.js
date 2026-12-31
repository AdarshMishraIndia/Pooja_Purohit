/**
 * searchable-select.js
 * Adds a type-to-search dropdown over a <select>. The <select> stays
 * hidden and remains the source of truth for value and events.
 * Depends on: nothing
 */
function makeSearchable(select) {
  const el = (tag, cls) => Object.assign(document.createElement(tag), { className: cls });
  const wrap    = el("div", "ss");
  const trigger = el("button", "filter-control ss-trigger");
  const panel   = el("div", "ss-panel");
  const search  = el("input", "filter-control ss-search");
  const list    = el("div", "ss-list");

  trigger.type = "button";
  trigger.setAttribute("aria-label", select.getAttribute("aria-label"));
  search.type = "text";
  search.placeholder = "Type to search…";
  panel.hidden = true;
  panel.append(search, list);
  wrap.append(trigger, panel);
  select.hidden = true;
  select.after(wrap);

  let matches = [];
  let active  = 0;

  const sync = () => {
    trigger.textContent = select.options[select.selectedIndex]?.text || "";
  };

  const close = () => { panel.hidden = true; };

  const choose = option => {
    select.value = option.value;
    sync();
    close();
    trigger.focus();
    select.dispatchEvent(new Event("input"));
    select.dispatchEvent(new Event("change"));
  };

  const highlight = index => {
    active = Math.max(0, Math.min(index, matches.length - 1));
    [...list.children].forEach((item, i) => item.classList.toggle("active", i === active));
    list.children[active]?.scrollIntoView({ block: "nearest" });
  };

  const render = () => {
    const q = search.value.trim().toLowerCase();
    // The "All …" entry is only listed when not searching.
    matches = [...select.options].filter(o => !q || (o.value && o.text.toLowerCase().includes(q)));
    list.replaceChildren(...matches.map(option => {
      const item = el("div", "ss-option");
      item.textContent = option.text;
      item.addEventListener("click", () => choose(option));
      return item;
    }));
    if (!matches.length) {
      const none = el("div", "ss-empty");
      none.textContent = "No matches";
      list.append(none);
    }
    highlight(q ? 0 : matches.findIndex(o => o.value === select.value));
  };

  const open = (query = "") => {
    panel.hidden = false;
    search.value = query;
    render();
    search.focus();
  };

  trigger.addEventListener("click", () => (panel.hidden ? open() : close()));

  // Typing on the closed, focused control opens it with that character.
  trigger.addEventListener("keydown", e => {
    const printable = e.key.length === 1 && e.key !== " " && !e.ctrlKey && !e.metaKey && !e.altKey;
    if (!printable && e.key !== "ArrowDown") return;
    e.preventDefault();
    open(printable ? e.key : "");
  });

  search.addEventListener("input", render);
  search.addEventListener("keydown", e => {
    if (e.key === "ArrowDown")    { e.preventDefault(); highlight(active + 1); }
    else if (e.key === "ArrowUp") { e.preventDefault(); highlight(active - 1); }
    else if (e.key === "Enter")   { e.preventDefault(); if (matches[active]) choose(matches[active]); }
    else if (e.key === "Escape")  { e.preventDefault(); close(); trigger.focus(); }
  });

  wrap.addEventListener("focusout", e => {
    if (!wrap.contains(e.relatedTarget)) close();
  });
  // Keep focus in the search box while clicking options or the scrollbar.
  panel.addEventListener("mousedown", e => { if (e.target !== search) e.preventDefault(); });

  select.syncSearchable = sync;
  sync();
}
