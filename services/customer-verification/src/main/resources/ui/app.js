(() => {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const money = (n) => Number(n).toLocaleString("en-CA", { style: "currency", currency: "CAD" });
  let customers = [];
  let simulated = [];

  function el(tag, attrs = {}, ...children) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) {
      if (k === "class") node.className = v; else node.setAttribute(k, v);
    }
    for (const c of children) node.append(c);
    return node;
  }

  async function api(path, options) {
    const res = await fetch(path, options);
    let body = null;
    try { body = await res.json(); } catch (_) { /* non-JSON error */ }
    return { ok: res.ok, status: res.status, body };
  }

  // ---------- setup
  function localOffset() {
    const m = -new Date().getTimezoneOffset();
    const sign = m >= 0 ? "+" : "-";
    const a = Math.abs(m);
    return `${sign}${String(Math.floor(a / 60)).padStart(2, "0")}:${String(a % 60).padStart(2, "0")}`;
  }
  function nowLocalInput() {
    const d = new Date();
    d.setMinutes(d.getMinutes() - d.getTimezoneOffset(), 0);
    return d.toISOString().slice(0, 16);
  }

  async function init() {
    $("offset").value = localOffset();
    $("when").value = nowLocalInput();
    const [c, s] = await Promise.all([api("/api/v1/customers"), api("/api/v1/simulated-transactions")]);
    customers = c.body || [];
    simulated = s.body || [];
    for (const cu of customers) $("customer").append(el("option", { value: cu.customer_id }, `${cu.customer_id} · ${cu.name}`));
    for (const t of simulated) $("sim").append(el("option", { value: t.transaction_id }, `${t.transaction_id} · ${t.scenario}`));
    showCustomer();
    refreshLedger();
    checkLink();
  }

  function showCustomer() {
    const c = customers.find((x) => x.customer_id === $("customer").value);
    $("customer-meta").textContent = c
      ? `${c.address} · SIN ${c.sin_masked} · wire limit ${money(c.wire_limit)}` : "";
  }

  async function checkLink() {
    const r = await api("/api/v1/ledger?limit=1");
    const node = $("link-status");
    node.className = "link-status " + (r.ok ? "up" : "down");
    node.textContent = r.ok ? "Clearance service reachable" : "Clearance service unreachable. Approved wires cannot be settled yet.";
  }

  // ---------- form
  $("customer").addEventListener("change", showCustomer);
  $("sim").addEventListener("change", () => {
    const t = simulated.find((x) => x.transaction_id === $("sim").value);
    if (!t) return;
    const m = t.timestamp.match(/^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}).*?([+-]\d{2}:\d{2}|Z)$/);
    if (!$("customer").querySelector(`option[value="${t.customer_id}"]`)) {
      $("customer").append(el("option", { value: t.customer_id }, `${t.customer_id} · not on file`));
    }
    $("customer").value = t.customer_id;
    $("amount").value = t.trans_amount;
    $("country").value = t.location.country;
    $("city").value = t.location.city;
    $("when").value = m ? m[1] : $("when").value;
    $("offset").value = m ? (m[2] === "Z" ? "+00:00" : m[2]) : $("offset").value;
    $("txid").value = t.transaction_id;
    showCustomer();
  });

  function readForm() {
    const when = $("when").value, off = $("offset").value.trim();
    if (!when || !/^[+-]\d{2}:\d{2}$/.test(off)) throw new Error("Enter a date, a time and a UTC offset such as -07:00.");
    if ($("amount").value === "") throw new Error("Enter an amount.");
    if (!/^[A-Za-z]{2}$/.test($("country").value.trim())) throw new Error("Enter the country as a two-letter code, for example CA.");
    const body = {
      customer_id: $("customer").value,
      trans_amount: Number($("amount").value),
      currency: "CAD",
      location: { city: $("city").value.trim(), country: $("country").value.trim().toUpperCase() },
      timestamp: `${when}:00${off}`,
    };
    if ($("txid").value.trim()) body.transaction_id = $("txid").value.trim();
    return body;
  }

  async function send(path) {
    const err = $("form-error");
    err.hidden = true;
    let body;
    try { body = readForm(); } catch (e) { err.textContent = e.message; err.hidden = false; return; }
    for (const id of ["submit", "verify-only"]) $(id).disabled = true;
    try {
      const r = await api(path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
      if (r.status === 400) { err.textContent = r.body.message; err.hidden = false; return; }
      render(r.body, path.endsWith("/verify"));
    } catch (e) {
      err.textContent = "The wire desk could not be reached. Check your connection and try again."; err.hidden = false;
    } finally {
      for (const id of ["submit", "verify-only"]) $(id).disabled = false;
      refreshLedger(); checkLink();
    }
  }
  $("wire-form").addEventListener("submit", (e) => { e.preventDefault(); send("/api/v1/transactions"); });
  $("verify-only").addEventListener("click", () => send("/api/v1/verify"));
  $("refresh").addEventListener("click", () => { refreshLedger(); checkLink(); });

  // ---------- rendering
  const VERDICTS = {
    SETTLED: ["ok", "Settled"], REJECTED: ["bad", "Rejected at clearance"], DECLINED: ["bad", "Declined"],
    HELD_FOR_REVIEW: ["warn", "Held for analyst review"], CLEARANCE_UNAVAILABLE: ["warn", "Approved, but clearance is unavailable"],
    CLEARANCE_ERROR: ["bad", "Clearance refused the request"],
  };
  const DECISION_TONE = { APPROVE: "ok", REVIEW: "warn", DECLINE: "bad" };

  function render(data, verifyOnly) {
    $("empty").hidden = true; $("result").hidden = false;
    const v = data.verification;
    const outcome = data.outcome || (verifyOnly ? `VERIFIED_${v.decision}` : "UNKNOWN");
    const [tone, label] = VERDICTS[outcome] || [DECISION_TONE[v.decision], `Verification: ${v.decision.toLowerCase()}`];
    const verdict = $("verdict");
    verdict.className = "verdict " + tone;
    verdict.textContent = `${label} · ${data.transaction.transaction_id} · ${money(data.transaction.trans_amount)}`;

    $("stage-1").className = "stage " + DECISION_TONE[v.decision];
    $("s1-result").textContent = `${v.decision === "APPROVE" ? "Approved" : v.decision === "REVIEW" ? "Needs review" : "Declined"} · risk ${v.risk_score}/100`;
    const r1 = $("s1-reasons"); r1.replaceChildren();
    for (const r of v.reasons) r1.append(el("li", {}, r.message, r.points ? el("span", { class: "pts" }, ` (+${r.points})`) : ""));

    const c = data.clearance, r2 = $("s2-reasons"); r2.replaceChildren();
    if (c && c.status) {
      $("stage-2").className = "stage " + (c.status === "SETTLED" ? "ok" : "bad");
      $("s2-result").textContent = c.status === "SETTLED"
        ? `Settled · ${c.settlement_id}${c.idempotent_replay ? " (repeat request, original result)" : ""}`
        : `Rejected · ${c.rejection_code}`;
      for (const k of c.checks) r2.append(el("li", {}, `${k.passed ? "Passed" : "Failed"}: ${k.detail}`));
    } else {
      $("stage-2").className = "stage";
      if (outcome === "CLEARANCE_UNAVAILABLE") $("s2-result").textContent = "Not reached. Retrying with the same transaction ID is safe.";
      else if (verifyOnly) $("s2-result").textContent = "Not requested. You chose verify only.";
      else $("s2-result").textContent = "Not sent. Only approved wires go to clearance.";
    }
  }

  async function refreshLedger() {
    const r = await api("/api/v1/ledger?limit=15");
    const body = $("ledger-body"); body.replaceChildren();
    const rows = r.ok && Array.isArray(r.body) ? r.body : [];
    $("ledger-empty").hidden = rows.length > 0 || !r.ok;
    for (const x of rows) {
      body.append(el("tr", {},
        el("td", {}, x.transaction_id), el("td", {}, x.customer_id),
        el("td", { class: "num" }, money(x.amount)),
        el("td", {}, el("span", { class: "pill " + (x.status === "SETTLED" ? "ok" : "bad") }, x.status === "SETTLED" ? "Settled" : "Rejected")),
        el("td", {}, x.settlement_id || x.rejection_code || ""),
        el("td", {}, new Date(x.processed_at).toLocaleString("en-CA"))));
    }
  }

  init();
})();
