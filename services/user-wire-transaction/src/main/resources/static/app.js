(() => {
  "use strict";
  const $ = (id) => document.getElementById(id);
  let customers = [];
  let scenarios = [];
  let unconfirmed = null; // { body, id } of a send that got no success answer, so that a resend reuses its ID

  const money = (n, cur) => {
    try { return Number(n).toLocaleString("en-CA", { style: "currency", currency: cur || "CAD" }); }
    catch (_) { return `${Number(n).toFixed(2)} ${cur || ""}`; }
  };
  const when = (iso) => (iso ? new Date(iso).toLocaleString() : "");

  function el(tag, attrs = {}, ...children) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) {
      if (k === "class") node.className = v; else node.setAttribute(k, v);
    }
    for (const c of children) if (c !== null && c !== undefined) node.append(c);
    return node;
  }

  async function api(path, options) {
    const res = await fetch(path, options);
    let body = null;
    try { body = await res.json(); } catch (_) { /* non-JSON */ }
    return { ok: res.ok, status: res.status, body };
  }

  function localOffset() {
    const m = -new Date().getTimezoneOffset();
    const a = Math.abs(m);
    return `${m >= 0 ? "+" : "-"}${String(Math.floor(a / 60)).padStart(2, "0")}:${String(a % 60).padStart(2, "0")}`;
  }
  function nowLocalInput() {
    const d = new Date();
    d.setMinutes(d.getMinutes() - d.getTimezoneOffset(), 0, 0);
    return d.toISOString().slice(0, 16);
  }

  function detail(w) {
    if (w.clearance && w.clearance.settlement_id) return w.clearance.settlement_id;
    if (w.clearance && w.clearance.rejection_code) return w.clearance.rejection_code;
    if (w.verification) return `${w.verification.decision} · risk ${w.verification.risk_score}`;
    if (w.last_error) return w.last_error;
    return "";
  }

  function newTransactionId() {
    const stamp = new Date().toISOString().replace(/\D/g, "").slice(0, 14);
    const random = Array.from(crypto.getRandomValues(new Uint8Array(4)), (b) => b.toString(16).padStart(2, "0"));
    return `UWT-${stamp}-${random.join("").toUpperCase()}`;
  }

  // ---------- result card
  function showResult(w, note) {
    const box = $("result");
    box.className = "result";
    box.replaceChildren();
    if (note) box.append(el("p", { class: "hint" }, note));
    box.append(el("span", { class: `status ${w.status}` }, w.status.replaceAll("_", " ")));
    box.append(el("p", { class: "big" }, money(w.trans_amount, w.currency)));
    const dl = el("dl");
    const add = (k, v) => { if (v !== undefined && v !== null && v !== "") dl.append(el("dt", {}, k), el("dd", {}, String(v))); };
    add("Transaction", w.transaction_id);
    add("Customer", w.customer_id);
    add("From", `${w.location.city ? w.location.city + ", " : ""}${w.location.country}`);
    add("Local time", w.timestamp);
    add("Attempts", w.attempts);
    if (w.verification) add("Risk decision", `${w.verification.decision} (score ${w.verification.risk_score})`);
    if (w.clearance) {
      add("Clearance", w.clearance.status);
      add("Settlement ID", w.clearance.settlement_id);
      add("Rejected by check", w.clearance.rejection_code);
    }
    if (w.status === "PENDING_RETRY") add("Next attempt", when(w.next_attempt_at));
    add("Last error", w.last_error);
    box.append(dl);
    if (w.verification && w.verification.reasons) {
      box.append(el("p", { class: "hint" }, "Why:"));
      const ul = el("ul", { class: "reasons" });
      for (const r of w.verification.reasons) ul.append(el("li", {}, `${r.message}${r.points ? ` (+${r.points})` : ""}`));
      box.append(ul);
    }
    if (w.clearance && w.clearance.checks) {
      const failed = w.clearance.checks.filter((c) => !c.passed);
      if (failed.length) {
        const ul = el("ul", { class: "reasons" });
        for (const c of failed) ul.append(el("li", {}, `${c.check}: ${c.detail}`));
        box.append(el("p", { class: "hint" }, "Failed clearance checks:"), ul);
      }
    }
  }

  // ---------- list
  async function refreshList() {
    const r = await api("/api/v1/wires?limit=50");
    const body = $("wires");
    body.replaceChildren();
    if (!r.ok || !Array.isArray(r.body)) {
      body.append(el("tr", {}, el("td", { colspan: "6" }, "Could not load wires.")));
      return;
    }
    if (r.body.length === 0) {
      body.append(el("tr", {}, el("td", { colspan: "6" }, "No wires yet.")));
      return;
    }
    for (const w of r.body) {
      const tr = el("tr", { tabindex: "0" },
        el("td", { class: "mono" }, w.transaction_id),
        el("td", {}, w.customer_id),
        el("td", { class: "num" }, money(w.trans_amount, w.currency)),
        el("td", {}, el("span", { class: `status ${w.status}` }, w.status.replaceAll("_", " "))),
        el("td", { class: "mono" }, detail(w)),
        el("td", {}, when(w.updated_at)));
      tr.addEventListener("click", () => showResult(w));
      tr.addEventListener("keydown", (e) => { if (e.key === "Enter") showResult(w); });
      body.append(tr);
    }
  }

  // ---------- form
  function showCustomer() {
    const c = customers.find((x) => x.customer_id === $("customer").value);
    $("customer-meta").textContent = c ? `${c.address} · SIN ${c.sin_masked} · wire limit ${money(c.wire_limit, "CAD")}` : "";
  }

  function fillFromScenario() {
    const s = scenarios.find((x) => x.transaction_id === $("scenario").value);
    if (!s) return;
    if (![...$("customer").options].some((o) => o.value === s.customer_id)) {
      $("customer").append(el("option", { value: s.customer_id }, `${s.customer_id} · (not a customer)`));
    }
    $("customer").value = s.customer_id;
    $("amount").value = s.trans_amount;
    $("currency").value = s.currency || "CAD";
    $("country").value = s.location.country;
    $("city").value = s.location.city || "";
    $("when").value = s.timestamp.slice(0, 16);
    $("offset").value = s.timestamp.slice(19) || "+00:00";
    $("txid").value = s.transaction_id;
    showCustomer();
  }

  async function send(e) {
    e.preventDefault();
    const err = $("form-error");
    err.hidden = true;
    const offset = $("offset").value.trim();
    if (!/^[+-]\d{2}:\d{2}$/.test(offset)) { err.textContent = "UTC offset must look like -07:00 or +05:30."; err.hidden = false; return; }
    if (!$("when").value) { err.textContent = "Choose the local date and time."; err.hidden = false; return; }
    const amount = Number($("amount").value);
    if (!(amount > 0)) { err.textContent = "Enter an amount greater than zero."; err.hidden = false; return; }
    const payload = {
      customer_id: $("customer").value,
      trans_amount: amount,
      currency: $("currency").value.trim() || "CAD",
      location: { city: $("city").value.trim(), country: $("country").value.trim().toUpperCase() },
      timestamp: `${$("when").value}:00${offset}`,
    };
    const typed = $("txid").value.trim();
    if (typed) {
      payload.transaction_id = typed;
    } else {
      // the same details resent after an error keep the same ID, so the wire cannot be created twice
      const details = JSON.stringify(payload);
      if (!unconfirmed || unconfirmed.body !== details) unconfirmed = { body: details, id: newTransactionId() };
      payload.transaction_id = unconfirmed.id;
    }
    $("send").disabled = true;
    $("send").textContent = "Sending…";
    try {
      const r = await api("/api/v1/wires", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload) });
      if (!r.ok) {
        err.textContent = (r.body && r.body.message) || `The wire could not be sent (HTTP ${r.status}).`;
        err.hidden = false;
        return;
      }
      showResult(r.body, r.status === 200 ? "This transaction ID was already sent; showing its current state." : null);
      $("txid").value = "";
      unconfirmed = null;
      refreshList();
    } catch (_) {
      err.textContent = "Network error: the wire may not have been saved. Check the list before resending.";
      err.hidden = false;
    } finally {
      $("send").disabled = false;
      $("send").textContent = "Send wire";
    }
  }

  async function init() {
    $("offset").value = localOffset();
    $("when").value = nowLocalInput();
    const [c, s] = await Promise.all([api("/api/v1/customers"), api("/api/v1/scenarios")]);
    const link = $("link");
    if (c.ok) {
      customers = c.body || [];
      link.className = "link up";
      link.textContent = "Connected to verification";
    } else {
      link.className = "link down";
      link.textContent = "Verification unreachable: wires are saved and sent when it is back";
    }
    scenarios = (s.ok && s.body) || [];
    for (const cu of customers) $("customer").append(el("option", { value: cu.customer_id }, `${cu.customer_id} · ${cu.name}`));
    for (const t of scenarios) $("scenario").append(el("option", { value: t.transaction_id }, `${t.transaction_id} · ${t.scenario}`));
    showCustomer();
    refreshList();
    setInterval(refreshList, 5000);
  }

  $("customer").addEventListener("change", showCustomer);
  $("scenario").addEventListener("change", fillFromScenario);
  $("wire-form").addEventListener("submit", send);
  $("refresh").addEventListener("click", refreshList);
  init();
})();
