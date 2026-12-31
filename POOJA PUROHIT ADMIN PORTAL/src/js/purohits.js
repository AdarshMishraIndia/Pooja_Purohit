/**
 * purohits.js
 * Manages the purohit list: loading from Firestore, filtering,
 * rendering list cards, and toggling verification status.
 * Depends on: firebase.js, utils.js
 */

/** @type {Array<Object>} */
let allPurohits = [];

/** @type {string} */
let activeFilter = "all";

// ── Internal helpers ────────────────────────────────────────

function showLoading() {
  document.getElementById("purohit-list").innerHTML =
    '<div class="loading-state"><div class="spinner"></div>Loading purohits…</div>';
}

function updateStats() {
  const total      = allPurohits.length;
  const verified   = allPurohits.filter(p => p.isVerified === true).length;
  const unverified = total - verified;
  document.getElementById("stat-total").textContent      = total;
  document.getElementById("stat-verified").textContent   = verified;
  document.getElementById("stat-unverified").textContent = unverified;
}

const norm = v => String(v || "").trim().toLowerCase();
const inputValue = id => document.getElementById(id).value;
const createdMs = p => p.createdAt?.toDate ? p.createdAt.toDate().getTime() : null;

// Rebuild a dropdown from loaded data, keeping the current choice if it still exists.
function fillSelect(id, allLabel, values) {
  const select   = document.getElementById(id);
  const previous = select.value;
  const unique   = new Map();
  values.forEach(v => { if (norm(v)) unique.set(norm(v), String(v).trim()); });
  const options  = [...unique].sort((a, b) => a[1].localeCompare(b[1]));
  select.innerHTML = `<option value="">${allLabel}</option>` +
    options.map(([key, label]) => `<option value="${escHtml(key)}">${escHtml(label)}</option>`).join("");
  select.value = unique.has(previous) ? previous : "";
  select.syncSearchable?.();
}

// Localities are limited to the selected city.
function refreshFilterOptions() {
  fillSelect("filter-city", "All cities", allPurohits.map(p => p.city));
  const city = inputValue("filter-city");
  fillSelect("filter-locality", "All localities",
    allPurohits.filter(p => !city || norm(p.city) === city).map(p => p.locality));
  fillSelect("filter-service", "All proficiencies",
    allPurohits.flatMap(p => p.proficiency || []));
}

function getFiltered() {
  const q            = norm(inputValue("search-input"));
  const city         = inputValue("filter-city");
  const locality     = inputValue("filter-locality");
  const service      = inputValue("filter-service");
  const availability = inputValue("filter-availability");
  const minExp       = inputValue("filter-experience");
  const from         = inputValue("filter-from");
  const to           = inputValue("filter-to");
  const sort         = inputValue("filter-sort");
  const fromMs       = from ? new Date(`${from}T00:00:00`).getTime() : null;
  const toMs         = to ? new Date(`${to}T23:59:59.999`).getTime() : null;

  const result = allPurohits.filter(p => {
    const created = createdMs(p);
    if (activeFilter === "verified"   && p.isVerified !== true) return false;
    if (activeFilter === "unverified" && p.isVerified === true) return false;
    if (q && ![p.name, p.phone, p.email, p.city, p.locality].some(v => norm(v).includes(q))) return false;
    if (city && norm(p.city) !== city) return false;
    if (locality && norm(p.locality) !== locality) return false;
    if (service && ![].concat(p.proficiency || []).some(v => norm(v) === service)) return false;
    if (availability && (p.isAvailable === true) !== (availability === "yes")) return false;
    if (minExp !== "" && !(p.experience >= Number(minExp))) return false;
    if (fromMs !== null && (created === null || created < fromMs)) return false;
    if (toMs !== null && (created === null || created > toMs)) return false;
    return true;
  });

  return result.sort((a, b) => {
    if (sort === "name") return norm(a.name).localeCompare(norm(b.name));
    const x = createdMs(a), y = createdMs(b);
    if (x === null || y === null) return (x === null) - (y === null); // undated last
    return sort === "oldest" ? x - y : y - x;
  });
}

// ── Public API ──────────────────────────────────────────────

async function loadPurohits() {
  showLoading();
  try {
    const snap = await db.collection("purohits").get();
    allPurohits = snap.docs.map(d => ({ id: d.id, ...d.data() }));
    updateStats();
    refreshFilterOptions();
    renderList();
  } catch (e) {
    document.getElementById("purohit-list").innerHTML =
      `<div class="empty-state">⚠ Failed to load data.<br><small>${escHtml(e.message)}</small></div>`;
  }
}

function renderList() {
  const list     = document.getElementById("purohit-list");
  const filtered = getFiltered();

  document.getElementById("result-count").textContent =
    `${filtered.length} of ${allPurohits.length} shown`;

  if (filtered.length === 0) {
    list.innerHTML = '<div class="empty-state">No purohits found matching your filter.</div>';
    return;
  }

  list.innerHTML = filtered.map(p => {
    const initials   = (p.name || "?").split(" ").map(w => w[0]).join("").substring(0, 2).toUpperCase();
    const isVerified = p.isVerified === true;
    const profSnip   = Array.isArray(p.proficiency)
      ? p.proficiency.slice(0, 2).join(", ")
      : (p.proficiency || "—");
    const rating = (typeof p.rating === "number" && p.rating > 0) ? `★ ${p.rating.toFixed(1)}` : "";

    return `
      <div class="purohit-card" id="card-${p.id}" onclick="openPurohitDetail('${p.id}')">
        <div class="avatar">${escHtml(initials)}</div>
        <div class="purohit-info">
          <div class="purohit-name">${escHtml(p.name || "Unnamed")}</div>
          <div class="purohit-meta">
            <span>Email: ${escHtml(p.email || "—")}</span>
            <span>Phone: ${escHtml(p.phone || "—")}</span>
            <span>Location: ${escHtml([p.locality, p.city].filter(Boolean).join(", ") || "—")}</span>
            <span>Registered: ${escHtml(formatTs(p.createdAt) || "—")}</span>
            ${profSnip ? `<span>${escHtml(profSnip)}</span>` : ""}
            ${rating   ? `<span>${rating}</span>` : ""}
            ${typeof p.experience === "number" ? `<span>${p.experience} yrs exp</span>` : ""}
          </div>
        </div>
        <span class="badge ${isVerified ? "badge-verified" : "badge-unverified"}">
          ${isVerified ? "Verified" : "Unverified"}
        </span>
        ${isVerified
          ? `<button class="action-btn btn-unverify" onclick="event.stopPropagation(); quickToggleVerify('${p.id}', false)">Unverify</button>`
          : `<button class="action-btn btn-verify"   onclick="event.stopPropagation(); quickToggleVerify('${p.id}', true)">Verify</button>`
        }
      </div>
    `;
  }).join("");
}

// Quick verify toggle from list card (no detail screen involved)
async function quickToggleVerify(id, value) {
  const listBtn = document.querySelector(`#card-${id} .action-btn`);
  if (listBtn) { listBtn.disabled = true; listBtn.textContent = "Saving…"; }

  try {
    await db.collection("purohits").doc(id).update({
      isVerified:  value,
      isAvailable: value,
      updatedAt:   firebase.firestore.FieldValue.serverTimestamp()
    });
    const p = allPurohits.find(x => x.id === id);
    if (p) { p.isVerified = value; p.isAvailable = value; }
    updateStats();
    renderList();
    showToast(value ? "Purohit verified ✓" : "Marked as unverified");
  } catch (e) {
    showToast("Error: " + e.message);
    if (listBtn) { listBtn.disabled = false; listBtn.textContent = value ? "Verify" : "Unverify"; }
  }
}

// ── Event wiring ────────────────────────────────────────────

["filter-city", "filter-locality", "filter-service"].forEach(id => {
  makeSearchable(document.getElementById(id));
});

document.getElementById("refresh-btn").addEventListener("click", loadPurohits);

document.querySelectorAll(".tab-btn").forEach(btn => {
  btn.addEventListener("click", () => {
    document.querySelectorAll(".tab-btn").forEach(b => b.classList.remove("active"));
    btn.classList.add("active");
    activeFilter = btn.dataset.filter;
    renderList();
  });
});

document.getElementById("search-input").addEventListener("input", renderList);

document.getElementById("filter-city").addEventListener("change", () => {
  refreshFilterOptions();
  renderList();
});

["filter-locality", "filter-service", "filter-availability", "filter-experience",
 "filter-from", "filter-to", "filter-sort"].forEach(id => {
  document.getElementById(id).addEventListener("input", renderList);
});

document.getElementById("clear-filters-btn").addEventListener("click", () => {
  ["search-input", "filter-city", "filter-locality", "filter-service",
   "filter-availability", "filter-experience", "filter-from", "filter-to"]
    .forEach(id => { document.getElementById(id).value = ""; });
  document.getElementById("filter-sort").value = "newest";
  document.getElementById("tab-all").click();
  refreshFilterOptions();
  renderList();
});