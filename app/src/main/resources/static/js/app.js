// MSHD 2.0 v3.0 multi-view emergency disaster data management application
import {
  CARRIER_LABELS, PROVINCE_NAMES, ROLE_LABELS, api, apiJson, catalogState,
  downloadAuthorizedFile, escapeHtml, fetchMediaBlob, fetchMediaRefBlob,
  formatTime, indicatorLabel, loadDictionaryCatalog, session, sourceName, subtypeLabel,
} from "./api.js?v=3.0.1";
import {
  formatGroupLabel, metricKeyOf, metricTitleOf, renderCategoryDonut,
  renderGroupedStatChart, renderRankedBars, renderTimelineChart,
} from "./charts.js?v=3.0.1";
import { SituationMap } from "./map-view.js?v=3.0.1";
import { createOperationsController } from "./operations.js?v=3.0.1";

const $ = (id) => document.getElementById(id);
const PAGE_SIZE = 20;

const state = {
  view: "overview",
  ovMode: "all",
  recMode: "all",
  recRecent: "",
  recMajor: "",
  recPage: 1,
  recTotal: 0,
  recSeq: 0,
  statsPayload: null,
  selectedMetric: "",
  drawerRecord: null,
  drawerVersions: [],
  drawerViewingVersion: null,
  drawerMediaUrl: null,
  repairTarget: null,
  activeOutputNo: "",
  lastOutputBatch: null,
  outMediaUrl: null,
  mapInstance: null,
};

let toastTimer = null;
function toast(text, isError = false) {
  const el = $("toast");
  el.textContent = text;
  el.classList.toggle("error", isError);
  el.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { el.hidden = true; }, 3200);
}

function setAlert(id, text, isError = false) {
  const el = $(id);
  el.textContent = text;
  el.classList.toggle("error", isError);
  el.hidden = !text;
}

function newBatchId(prefix = "WEB") {
  return prefix + "-" + crypto.randomUUID().slice(0, 18).toUpperCase();
}

function hasRole(allowed) {
  return allowed.split(" ").includes(session.role);
}

function statusPill(text) {
  const cls = text === "待校核" || text === "部分成功" ? "warn"
    : (text === "失败" || text === "全部失败" || text === "FAILED" || text === "ABORTED" || text === "DENIED" ? "danger"
      : (text === "已受理" || text === "SENT" || text === "RUNNING" ? "info" : ""));
  return `<span class="pill ${cls}">${escapeHtml(text)}</span>`;
}

const ops = createOperationsController({
  toast,
  setAlert,
  statusPill,
  onSendToApiIngest: (code, desc) => {
    switchView("ingest");
    const apiTabBtn = $("ingest-tabs").querySelector('[data-tab="api"]');
    if (apiTabBtn) apiTabBtn.click();
    const form = $("api-ingest-form");
    form.elements.request_no.value = newBatchId("API");
    form.elements.items_json.value = JSON.stringify([
      { line_no: 1, business_code: code, description: desc },
    ], null, 2);
    toast("已将组装编码填入开放 JSON 接口接入表单");
  },
  onAfterRestore: async () => {
    await refreshDynamicDictionary();
  },
});

// =========================================================================
// Dynamic Dictionary Synchronization (FR-17 / NFR-08)
// =========================================================================
async function refreshDynamicDictionary() {
  try {
    await loadDictionaryCatalog();
    $("dict-badge").textContent = `字典 v${catalogState.version}`;
    syncFilterDropdowns();
    ops.populateCodecSelects();
  } catch (err) {
    toast("同步编码字典失败：" + err.message, true);
  }
}

function syncFilterDropdowns() {
  const srcSel = $("rec-source-select");
  const prevSrc = srcSel.value;
  srcSel.innerHTML = `<option value="">全部来源</option>` + Object.entries(catalogState.sources)
    .sort((a, b) => a[0].localeCompare(b[0]))
    .map(([k, v]) => `<option value="${escapeHtml(k)}">${escapeHtml(k)} · ${escapeHtml(v)}</option>`).join("");
  srcSel.value = prevSrc;

  const carSel = $("rec-carrier-select");
  const prevCar = carSel.value;
  carSel.innerHTML = `<option value="">全部载体</option>` + Object.entries(catalogState.carriers)
    .sort((a, b) => a[0].localeCompare(b[0]))
    .map(([k, v]) => `<option value="${escapeHtml(k)}">${escapeHtml(k)} · ${escapeHtml(v)}</option>`).join("");
  carSel.value = prevCar;

  syncRecordSubtypeAndIndicator();
}

function syncRecordSubtypeAndIndicator() {
  const major = state.recMajor;
  const subSel = $("rec-subtype-select");
  const indSel = $("rec-indicator-select");
  const prevSub = subSel.value;
  const prevInd = indSel.value;

  const majorsToShow = major ? [major] : ["1", "2", "3", "4", "5"];
  const subs = [];
  for (const m of majorsToShow) {
    for (const s of catalogState.subtypes[m] || []) {
      subs.push(s);
    }
  }
  subSel.innerHTML = `<option value="">全部子类</option>` + subs
    .map(s => `<option value="${escapeHtml(s.code)}">${escapeHtml(s.code)} · ${escapeHtml(catalogState.majors[s.major] || "")} / ${escapeHtml(s.name)}</option>`).join("");
  if (subs.some(s => s.code === prevSub)) subSel.value = prevSub;

  const inds = new Map();
  for (const m of majorsToShow) {
    for (const i of catalogState.indicators[m] || []) {
      const label = major ? `${i.code} · ${i.name}` : `${i.code} · ${i.name} (${catalogState.majors[m] || m})`;
      if (!inds.has(i.code)) inds.set(i.code, label);
      else if (!major) inds.set(i.code, `${i.code} · 多大类通用指标`);
    }
  }
  indSel.innerHTML = `<option value="">全部指标</option>` + [...inds.entries()]
    .sort((a, b) => a[0].localeCompare(b[0]))
    .map(([code, label]) => `<option value="${escapeHtml(code)}">${escapeHtml(label)}</option>`).join("");
  if (inds.has(prevInd)) indSel.value = prevInd;
}

// =========================================================================
// Session, Navigation & Trace Inspector
// =========================================================================
session.onUnauthorized = () => {
  signOut("会话已失效，请重新登录。");
};

session.onTrace = (trace) => {
  $("trace-meta").textContent = `${trace.at} · ${trace.method} ${trace.path} (${trace.status})`;
  $("trace-json").textContent = typeof trace.body === "string"
    ? trace.body
    : JSON.stringify(trace.body, null, 2);
};

function signOut(reason = "") {
  session.token = "";
  session.role = "";
  session.username = "";
  closeDrawer();
  closeRepairModal();
  ops.closeRegionPicker();
  $("app-shell").hidden = true;
  $("login-view").hidden = false;
  $("login-form").elements.password.value = "";
  setAlert("login-error", reason, Boolean(reason));
  $("login-form").elements.username.focus();
}

function applyRoleVisibility() {
  document.querySelectorAll("[data-role]").forEach(el => {
    el.hidden = !hasRole(el.dataset.role);
  });
}

function switchView(targetView) {
  const navBtn = document.querySelector(`.nav-item[data-view="${targetView}"]`);
  if (!navBtn || navBtn.hidden) return;
  state.view = targetView;
  document.querySelectorAll(".nav-item").forEach(b => b.classList.toggle("active", b.dataset.view === targetView));
  document.querySelectorAll("[data-view-panel]").forEach(p => {
    p.hidden = p.dataset.viewPanel !== targetView;
  });
  if (targetView === "overview") loadOverview();
  else if (targetView === "records") loadRecords(state.recPage);
  else if (targetView === "ingest") loadIngestDashboard();
  else if (targetView === "codec") ops.loadCodecView();
  else if (targetView === "stats") loadStatistics();
  else if (targetView === "map") loadMapView();
  else if (targetView === "outputs") loadOutputsView();
  else if (targetView === "accounts") loadAccountsView();
  else if (targetView === "system") loadSystemView();
  else if (targetView === "audit") ops.loadAuditView(1);
  else if (targetView === "backups") ops.loadBackupsView();
}

$("login-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const form = e.currentTarget;
  const btn = form.querySelector("button[type=submit]");
  btn.disabled = true;
  setAlert("login-error", "");
  try {
    const creds = Object.fromEntries(new FormData(form));
    const res = await apiJson("/auth/login", "POST", creds);
    session.token = res.token;
    session.role = res.role;
    session.username = res.username || creds.username;
    $("user-badge").textContent = `${session.username} · ${ROLE_LABELS[session.role] || session.role}`;
    applyRoleVisibility();
    form.reset();
    $("login-view").hidden = true;
    $("app-shell").hidden = false;
    $("upload-form").elements.request_no.value = newBatchId("WEB");
    $("api-ingest-form").elements.request_no.value = newBatchId("API");
    $("db-import-form").elements.request_no.value = newBatchId("DB");
    $("out-create-form").elements.request_no.value = newBatchId("OUT");
    loadApiMixedSample();
    await refreshDynamicDictionary();
    if (session.role === "ADMIN") {
      api("/policy").then(p => { $("window-badge").textContent = `实时窗口 · ${p.live_days} 天`; }).catch(() => {});
    }
    const firstView = session.role === "REQUESTER" ? "outputs" : "overview";
    switchView(firstView);
  } catch (err) {
    setAlert("login-error", err.message, true);
  } finally {
    btn.disabled = false;
  }
});

$("logout-btn").addEventListener("click", () => signOut());
$("side-nav").addEventListener("click", (e) => {
  const btn = e.target.closest(".nav-item");
  if (btn) switchView(btn.dataset.view);
});
$("toggle-trace-btn").addEventListener("click", () => {
  $("trace-panel").hidden = !$("trace-panel").hidden;
});
$("close-trace-btn").addEventListener("click", () => { $("trace-panel").hidden = true; });

// Region picker triggers
$("rec-region-pick-btn").addEventListener("click", () => ops.openRegionPicker($("rec-region-input")));
$("stats-region-pick-btn").addEventListener("click", () => ops.openRegionPicker($("stats-region-input")));
$("map-region-pick-btn").addEventListener("click", () => ops.openRegionPicker($("map-region-input")));

// =========================================================================
// 1. Overview Dashboard (Exact Server-Side Aggregation)
// =========================================================================
async function loadOverview() {
  try {
    const ov = await api("/overview?mode=" + encodeURIComponent(state.ovMode));
    $("kpi-valid").textContent = String(ov.valid_count ?? 0);
    $("kpi-total-foot").textContent = `当前视图总计 ${ov.total_count ?? 0} 条（已归档 ${ov.archived_count ?? 0} 条）`;
    $("kpi-review").textContent = String(ov.review_count ?? 0);
    $("kpi-exceptions").textContent = String(ov.exception_count ?? 0);
    $("kpi-provinces").textContent = String(ov.province_count ?? 0);
    $("kpi-sources-foot").textContent = `覆盖数据源 ${ov.source_count ?? 0} 个`;
    $("kpi-mapped").textContent = String(ov.mapped_count ?? 0);

    updateExceptionBadge(ov.exception_count ?? 0);
    renderCategoryDonut($("ov-donut"), ov.by_major || []);
    renderRankedBars(
      $("ov-sources"),
      (ov.by_source || []).map(s => ({
        label: `${s.source_name || sourceName(s.source_code)} (${s.source_code})`,
        count: s.count,
      })),
      "当前范围无数据源记录"
    );
    renderTimelineChart($("ov-timeline"), ov.by_day || []);

    const latest = ov.latest_records || [];
    const tbody = $("ov-latest-rows");
    if (!latest.length) {
      tbody.innerHTML = `<tr><td colspan="4" class="empty-cell">暂无灾情记录，可在「接入与异常校核」导入样例</td></tr>`;
    } else {
      tbody.innerHTML = latest.map(r => `
        <tr class="clickable-row" data-rid="${r.record_id}">
          <td>${escapeHtml(r.region_name || r.region_code)}<small>${escapeHtml(formatTime(r.quake_time))}</small></td>
          <td>${escapeHtml(r.major_name + " / " + r.subtype_name)}<small>${escapeHtml(r.indicator_name)}</small></td>
          <td><strong>${escapeHtml([r.indicator_value, r.unit].filter(Boolean).join(" ") || "媒体附件")}</strong></td>
          <td>${statusPill(r.quality_status)}</td>
        </tr>`).join("");
      tbody.querySelectorAll("tr[data-rid]").forEach(tr => {
        tr.style.cursor = "pointer";
        tr.addEventListener("click", () => openDetailDrawer(Number(tr.dataset.rid)));
      });
    }
  } catch (err) {
    toast("加载态势总览失败：" + err.message, true);
  }
}

function updateExceptionBadge(count) {
  const b = $("nav-exc-badge");
  b.textContent = String(count);
  b.hidden = !count;
}

$("ov-mode-tabs").addEventListener("click", (e) => {
  const btn = e.target.closest(".seg-tab");
  if (!btn) return;
  state.ovMode = btn.dataset.mode;
  $("ov-mode-tabs").querySelectorAll(".seg-tab").forEach(b => b.classList.toggle("active", b === btn));
  loadOverview();
});
$("ov-refresh-btn").addEventListener("click", loadOverview);
$("ov-go-ingest").addEventListener("click", () => switchView("ingest"));
$("kpi-go-exc").addEventListener("click", () => switchView("ingest"));
$("kpi-go-map").addEventListener("click", () => switchView("map"));
$("ov-go-list").addEventListener("click", () => switchView("records"));

// =========================================================================
// 2. Records List View (Full FR-10 Filters + 5 Major Categories + Export)
// =========================================================================
function buildRecordFilterParams() {
  const form = $("filter-form");
  const params = new URLSearchParams();
  params.set("mode", state.recMode);
  if (state.recMode === "live" && state.recRecent) params.set("recent", state.recRecent);
  if (state.recMajor) params.set("major_code", state.recMajor);
  for (const [k, v] of new FormData(form)) {
    const val = String(v).trim();
    if (!val) continue;
    if ((k === "effective_from" || k === "effective_to") && val.length === 16) {
      params.set(k, val + ":00");
    } else {
      params.set(k, val);
    }
  }
  return params;
}

function buildRecordQuery(targetPage) {
  const params = buildRecordFilterParams();
  params.set("page", String(targetPage));
  params.set("size", String(PAGE_SIZE));
  return params;
}

async function loadRecords(targetPage = 1) {
  const seq = ++state.recSeq;
  setAlert("rec-error", "");
  $("rec-prev").disabled = true;
  $("rec-next").disabled = true;
  try {
    const params = buildRecordQuery(targetPage);
    const data = await api("/records?" + params.toString());
    if (seq !== state.recSeq) return;
    state.recPage = data.page;
    state.recTotal = data.total;

    const modeLabel = state.recMode === "live"
      ? (state.recRecent ? `最近 ${state.recRecent}` : "实时窗口")
      : (state.recMode === "archive" ? "仅归档" : "全部（含归档）");
    const majorLabel = state.recMajor ? ` · ${catalogState.majors[state.recMajor] || ("大类 " + state.recMajor)}` : "";
    $("rec-summary").textContent = `当前筛选：${modeLabel}${majorLabel} · 共匹配 ${data.total} 条记录 · 第 ${data.page} 页`;
    $("rec-page-info").textContent = `共 ${data.total} 条 · 第 ${data.page} / ${Math.max(1, Math.ceil(data.total / PAGE_SIZE))} 页`;

    const tbody = $("rec-rows");
    if (!data.records.length) {
      tbody.innerHTML = `<tr><td colspan="7" class="empty-cell">没有符合当前组合条件的灾情记录</td></tr>`;
    } else {
      tbody.innerHTML = data.records.map(r => `
        <tr>
          <td class="code-cell">${escapeHtml(r.business_code)}</td>
          <td>${escapeHtml(r.region_name)}<small>${escapeHtml(formatTime(r.quake_time))}</small></td>
          <td>${escapeHtml(r.source_name)}<small>${escapeHtml(r.carrier_name)} · 来源 ${escapeHtml(r.source_code)}</small></td>
          <td>${escapeHtml(r.major_name + " / " + r.subtype_name)}<small>${escapeHtml(r.indicator_name)}</small></td>
          <td><strong>${escapeHtml([r.indicator_value, r.unit].filter(Boolean).join(" ") || (r.media_name ? "媒体附件" : "—"))}</strong></td>
          <td>${statusPill(r.quality_status)} ${r.archived ? '<span class="pill muted-pill">已归档</span>' : ""}<small>v${r.version_no} · ${escapeHtml(r.effective_time_basis || "")}</small></td>
          <td><button type="button" class="btn ghost sm" data-detail-id="${r.record_id}">详情</button></td>
        </tr>`).join("");
      tbody.querySelectorAll("button[data-detail-id]").forEach(b => {
        b.addEventListener("click", () => openDetailDrawer(Number(b.dataset.detailId)));
      });
    }
  } catch (err) {
    if (seq === state.recSeq) setAlert("rec-error", err.message, true);
  } finally {
    if (seq === state.recSeq) {
      $("rec-prev").disabled = state.recPage <= 1;
      $("rec-next").disabled = state.recPage * PAGE_SIZE >= state.recTotal;
    }
  }
}

$("rec-major-bar").addEventListener("click", (e) => {
  const btn = e.target.closest(".major-pill");
  if (!btn) return;
  state.recMajor = btn.dataset.major || "";
  $("rec-major-bar").querySelectorAll(".major-pill").forEach(b => b.classList.toggle("active", b === btn));
  syncRecordSubtypeAndIndicator();
  loadRecords(1);
});

$("rec-quick-bar").addEventListener("click", (e) => {
  const btn = e.target.closest(".pill-btn");
  if (!btn) return;
  state.recMode = btn.dataset.mode;
  state.recRecent = btn.dataset.recent || "";
  $("rec-quick-bar").querySelectorAll(".pill-btn").forEach(b => b.classList.toggle("active", b === btn));
  loadRecords(1);
});

$("filter-form").addEventListener("submit", (e) => { e.preventDefault(); loadRecords(1); });
$("filter-reset-btn").addEventListener("click", () => {
  $("filter-form").reset();
  state.recMajor = "";
  $("rec-major-bar").querySelectorAll(".major-pill").forEach(b => b.classList.toggle("active", b.dataset.major === ""));
  syncRecordSubtypeAndIndicator();
  loadRecords(1);
});
$("rec-prev").addEventListener("click", () => loadRecords(state.recPage - 1));
$("rec-next").addEventListener("click", () => loadRecords(state.recPage + 1));

$("export-rec-csv").addEventListener("click", async () => {
  try {
    const params = buildRecordFilterParams();
    params.set("format", "csv");
    await downloadAuthorizedFile("/records/export?" + params.toString(), "MSHD2.0-灾情解码表.csv");
    toast("已开始下载解码 CSV 表格");
  } catch (err) {
    toast(err.message, true);
  }
});

$("export-rec-xlsx").addEventListener("click", async () => {
  try {
    const params = buildRecordFilterParams();
    params.set("format", "xlsx");
    await downloadAuthorizedFile("/records/export?" + params.toString(), "MSHD2.0-灾情解码表.xlsx");
    toast("已开始下载解码 Excel 表格（编码列已锁定文本格式）");
  } catch (err) {
    toast(err.message, true);
  }
});

// =========================================================================
// 3. Ingest & Exception Queue View (Excel + Batch Media + API Demo + DB)
// =========================================================================
$("ingest-tabs").addEventListener("click", (e) => {
  const btn = e.target.closest(".tab-btn");
  if (!btn) return;
  const tab = btn.dataset.tab;
  $("ingest-tabs").querySelectorAll(".tab-btn").forEach(b => b.classList.toggle("active", b === btn));
  document.querySelectorAll("[data-tab-panel]").forEach(p => { p.hidden = p.dataset.tabPanel !== tab; });
});

async function loadIngestDashboard() {
  try {
    const [exceptions, batches] = await Promise.all([
      api("/ingest/exceptions"),
      api("/ingest/requests?limit=50"),
    ]);
    updateExceptionBadge(exceptions.length);
    renderExceptionTable(exceptions);
    renderBatchList(batches);
  } catch (err) {
    toast("加载接入与异常队列失败：" + err.message, true);
  }
}

function renderExceptionTable(items) {
  const tbody = $("exc-rows");
  if (!items.length) {
    tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">当前无待处理异常记录</td></tr>`;
    return;
  }
  tbody.innerHTML = items.map((item, idx) => {
    const orig = item.original || {};
    const out = item.outcome || {};
    const code = typeof orig.business_code === "string"
      ? orig.business_code
      : (orig.business_code?.original_display || out.business_code || "—");
    const rawVal = orig.description || [orig.indicator_value, orig.unit].filter(Boolean).join(" ") || "—";
    const errs = (out.errors || []).map(e => `<span class="pill danger">${escapeHtml(e.segment)}</span> ${escapeHtml(e.reason)}`).join("<br>");
    return `
      <tr>
        <td><strong>${escapeHtml(item.request_no)}</strong><small>第 ${item.line_no} 行 · ${escapeHtml(item.origin)}</small></td>
        <td class="code-cell">${escapeHtml(code)}</td>
        <td>${escapeHtml(rawVal)}</td>
        <td>${statusPill(out.result || "失败")}</td>
        <td>${errs || "—"}</td>
        <td><button type="button" class="btn primary sm" data-repair-idx="${idx}">补正</button></td>
      </tr>`;
  }).join("");
  tbody.querySelectorAll("button[data-repair-idx]").forEach(b => {
    b.addEventListener("click", () => openRepairModal(items[Number(b.dataset.repairIdx)]));
  });
}

function renderBatchList(batches) {
  const tbody = $("batch-list-rows");
  if (!batches.length) {
    tbody.innerHTML = `<tr><td colspan="9" class="empty-cell">暂无接入批次记录</td></tr>`;
    return;
  }
  tbody.innerHTML = batches.map(b => `
    <tr>
      <td><strong>${escapeHtml(b.request_no)}</strong></td>
      <td>${escapeHtml(b.owner === "PROVIDER" ? "数据提供接口" : "管理端导入")}</td>
      <td>${statusPill(b.status)}</td>
      <td>${b.total_count}</td>
      <td>${Math.max(0, (b.success_count || 0) - (b.review_count || 0))}</td>
      <td>${b.review_count || 0}</td>
      <td>${b.failed_count || 0}</td>
      <td>${escapeHtml(formatTime(b.received_at))}</td>
      <td><button type="button" class="btn ghost sm" data-inspect-batch="${escapeHtml(b.request_no)}">查看明细</button></td>
    </tr>`).join("");
  tbody.querySelectorAll("button[data-inspect-batch]").forEach(b => {
    b.addEventListener("click", () => inspectBatch(b.dataset.inspectBatch));
  });
}

async function inspectBatch(requestNo) {
  try {
    const res = await api("/ingest/requests/" + encodeURIComponent(requestNo));
    $("batch-inspect-title").textContent = `批次 ${requestNo} 逐条校验明细（共 ${res.total_count} 条）`;
    const tbody = $("batch-inspect-rows");
    tbody.innerHTML = (res.items || []).map(it => `
      <tr>
        <td>${it.line_no}</td>
        <td class="code-cell">${escapeHtml(it.business_code || "—")}</td>
        <td>${statusPill(it.result)}</td>
        <td>${it.record_id ? `#${it.record_id} · v${it.version_no}` : "—"}</td>
        <td>${(it.errors || []).map(e => `${escapeHtml(e.segment)}：${escapeHtml(e.reason)}`).join("；") || "通过"}</td>
      </tr>`).join("");
    $("batch-inspect-box").hidden = false;
  } catch (err) {
    toast("读取批次明细失败：" + err.message, true);
  }
}

$("close-batch-inspect").addEventListener("click", () => { $("batch-inspect-box").hidden = true; });
$("ingest-refresh-btn").addEventListener("click", loadIngestDashboard);

$("upload-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const form = e.currentTarget;
  const btn = form.querySelector("button[type=submit]");
  btn.disabled = true;
  $("upload-batch-detail").hidden = true;
  setAlert("upload-status", "正在上传表格并提交校验批次…");
  try {
    const reqNo = form.elements.request_no.value.trim();
    let res = await api("/ingest/requests/excel", { method: "POST", body: new FormData(form) });
    for (let i = 0; res.status !== "已完成" && i < 45; i++) {
      await new Promise(r => setTimeout(r, 320));
      res = await api("/ingest/requests/" + encodeURIComponent(reqNo));
    }
    const valid = res.success_count - res.review_count;
    setAlert("upload-status", `批次 ${reqNo} 处理完成：共 ${res.total_count} 条，有效 ${valid} 条，待校核 ${res.review_count} 条，隔离 ${res.failed_count} 条。`);
    $("upload-batch-rows").innerHTML = (res.items || []).map(it => `
      <tr>
        <td>${it.line_no}</td>
        <td class="code-cell">${escapeHtml(it.business_code || "—")}</td>
        <td>${statusPill(it.result)}</td>
        <td>${(it.errors || []).map(x => `${escapeHtml(x.segment)} · ${escapeHtml(x.reason)}`).join("；") || "校验通过"}</td>
      </tr>`).join("");
    $("upload-batch-detail").hidden = false;
    form.reset();
    form.elements.request_no.value = newBatchId("WEB");
    loadIngestDashboard();
  } catch (err) {
    setAlert("upload-status", err.message, true);
  } finally {
    btn.disabled = false;
  }
});

// Multi-file media preview & batch upload
$("media-files-input").addEventListener("change", (e) => {
  const files = [...(e.target.files || [])];
  const wrap = $("media-queue-wrap");
  const tbody = $("media-queue-rows");
  if (!files.length) { wrap.hidden = true; return; }
  if (files.length === 1) {
    const m = files[0].name.match(/^([0-9]{36})\./);
    if (m) {
      $("media-form").elements.business_code.value = m[1];
      toast("已从文件名自动识别 36 位业务编码");
    }
  } else {
    $("media-form").elements.business_code.value = "";
  }
  tbody.innerHTML = files.map((file, idx) => {
    const m = file.name.match(/^([0-9]{36})\./);
    const code = m ? m[1] : "";
    const carrier = code ? (CARRIER_LABELS[code[29]] || code[29]) : "文件名缺 36 位码";
    return `<tr data-mq-idx="${idx}">
      <td>${escapeHtml(file.name)}</td>
      <td class="code-cell">${escapeHtml(code || "—")}</td>
      <td>${escapeHtml(carrier)}</td>
      <td data-mq-status>${code ? '<span class="pill info">待上传</span>' : '<span class="pill danger">命名不规范</span>'}</td>
    </tr>`;
  }).join("");
  wrap.hidden = false;
});

$("fill-maduo-coord").addEventListener("click", () => {
  const f = $("media-form").elements;
  f.longitude.value = "98.21";
  f.latitude.value = "34.62";
  f.coordinate_source.value = "青海玛多课程教学样例坐标";
});

$("media-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const form = e.currentTarget;
  const files = [...(form.elements.files.files || [])];
  if (!files.length) {
    setAlert("media-status", "请至少选择一个媒体文件", true);
    return;
  }
  const f = Object.fromEntries(new FormData(form));
  const coords = {};
  if (f.longitude || f.latitude || f.coordinate_source) {
    if (!f.longitude || !f.latitude || !f.coordinate_source) {
      setAlert("media-status", "经度、纬度与坐标来源须同时填写", true);
      return;
    }
    coords.longitude = Number(f.longitude);
    coords.latitude = Number(f.latitude);
    coords.coordinate_source = f.coordinate_source.trim();
  }

  const btn = form.querySelector("button[type=submit]");
  btn.disabled = true;
  setAlert("media-status", `正在依次上传 ${files.length} 个媒体文件并执行魔数校验…`);
  let okCount = 0;
  let reviewCount = 0;
  let failCount = 0;
  for (let i = 0; i < files.length; i++) {
    const file = files[i];
    const rowStatus = $("media-queue-rows").querySelector(`tr[data-mq-idx="${i}"] [data-mq-status]`);
    const match = file.name.match(/^([0-9]{36})\./);
    const code = files.length === 1 && f.business_code?.trim()
      ? f.business_code.trim()
      : (match ? match[1] : "");
    if (!code) {
      failCount++;
      if (rowStatus) rowStatus.innerHTML = `<span class="pill danger">失败：文件名非 36 位编码</span>`;
      continue;
    }
    try {
      const body = new FormData();
      body.set("file", file);
      body.set("metadata", JSON.stringify({ business_code: code, ...coords }));
      const res = await api("/media", { method: "POST", body });
      if (res.result === "待校核") reviewCount++;
      else okCount++;
      if (rowStatus) rowStatus.innerHTML = `${statusPill(res.result)} <small>#${res.record_id} v${res.version_no}</small>`;
    } catch (err) {
      failCount++;
      if (rowStatus) rowStatus.innerHTML = `<span class="pill danger">失败</span> <small>${escapeHtml(err.message)}</small>`;
    }
  }
  setAlert("media-status",
    `批量上传完成：共 ${files.length} 个文件，有效 ${okCount}，待校核 ${reviewCount}，失败 ${failCount}。`,
    failCount > 0 && okCount === 0 && reviewCount === 0);
  btn.disabled = false;
  loadIngestDashboard();
});

// JSON API Ingest Demo Tab
function loadApiMixedSample() {
  const form = $("api-ingest-form");
  form.elements.request_no.value = newBatchId("API");
  form.elements.items_json.value = JSON.stringify([
    { line_no: 1, business_code: "632626200206202105220204001010302001", description: "500平方米" },
    { line_no: 2, business_code: "632626200206202105220204001010203002", description: "严重" },
    { line_no: 3, business_code: "632626200206202105220204001010203001", description: "500平方米" },
    { line_no: 4, business_code: "63262620020620210522020400101030200", description: "300平方米" },
  ], null, 2);
}

$("api-load-mixed-btn").addEventListener("click", () => {
  loadApiMixedSample();
  toast("已载入混合校验样例（有效 + 程度 + 单位待校核 + 截断隔离）");
});

$("api-ingest-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const form = e.currentTarget;
  const btn = form.querySelector("button[type=submit]");
  btn.disabled = true;
  $("api-ingest-detail").hidden = true;
  setAlert("api-ingest-status", "正在调用 POST /api/v1/ingest/requests 并轮询终态…");
  try {
    const key = form.elements.provider_key.value.trim();
    const reqNo = form.elements.request_no.value.trim();
    const items = JSON.parse(form.elements.items_json.value);
    const headers = { "X-MSHD-Key": key };
    let res = await apiJson("/ingest/requests", "POST", { request_no: reqNo, items }, { headers, skipAuth: true });
    for (let i = 0; res.status !== "已完成" && i < 45; i++) {
      await new Promise(r => setTimeout(r, 320));
      res = await api("/ingest/requests/" + encodeURIComponent(reqNo), { headers, skipAuth: true });
    }
    const valid = res.success_count - res.review_count;
    setAlert("api-ingest-status",
      `开放接口批次 ${reqNo} 完成：共 ${res.total_count} 条，有效 ${valid}，待校核 ${res.review_count}，隔离 ${res.failed_count}（同号再点可验证幂等重放）。`);
    $("api-ingest-rows").innerHTML = (res.items || []).map(it => `
      <tr>
        <td>${it.line_no}</td>
        <td class="code-cell">${escapeHtml(it.business_code || "—")}</td>
        <td>${statusPill(it.result)}</td>
        <td>${it.record_id ? `#${it.record_id} v${it.version_no}` : "—"}</td>
        <td>${(it.errors || []).map(x => `${escapeHtml(x.segment)}：${escapeHtml(x.reason)}`).join("；") || "通过"}</td>
      </tr>`).join("");
    $("api-ingest-detail").hidden = false;
    loadIngestDashboard();
  } catch (err) {
    setAlert("api-ingest-status", err.message, true);
  } finally {
    btn.disabled = false;
  }
});

$("db-import-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const form = e.currentTarget;
  setAlert("db-import-status", "正在连接只读来源库读取游标…");
  try {
    const f = Object.fromEntries(new FormData(form));
    const res = await apiJson("/ingest/database", "POST", {
      request_no: f.request_no.trim(),
      after_id: Number(f.after_id),
      limit: Number(f.limit),
    });
    setAlert("db-import-status", `导入受理完成：读取 ${res.count} 条，下一游标 after_id = ${res.next_after_id}`);
    form.elements.request_no.value = newBatchId("DB");
    loadIngestDashboard();
  } catch (err) {
    setAlert("db-import-status", err.message, true);
  }
});

// =========================================================================
// 4. Statistics & Analytics View (SUM + MAX_AVG + DISTRIBUTION + Drilldown)
// =========================================================================
async function loadStatistics() {
  const form = $("stats-filter-form");
  const params = new URLSearchParams();
  for (const [k, v] of new FormData(form)) {
    if (String(v).trim()) params.set(k, String(v).trim());
  }
  const groupBy = params.get("group_by") || "source";
  try {
    const mapParams = new URLSearchParams({ mode: params.get("mode") || "all", quality_status: "有效" });
    if (params.get("region_prefix")) mapParams.set("region_prefix", params.get("region_prefix"));
    const [statsData, mapSummary] = await Promise.all([
      api("/statistics?" + params.toString()),
      api("/map?" + mapParams.toString()),
    ]);
    state.statsPayload = statsData;

    $("stats-basis-banner").innerHTML =
      `<strong>统计口径：</strong>${escapeHtml(statsData.basis)}　｜　<strong>有效样本：</strong>${statsData.total_valid_records ?? 0} 条　｜　<strong>更新时间：</strong>${escapeHtml(formatTime(statsData.as_of))}`;

    const rows = statsData.data || [];
    const metrics = new Map();
    for (const r of rows) {
      const mk = metricKeyOf(r);
      if (!metrics.has(mk)) metrics.set(mk, { key: mk, title: metricTitleOf(r), rows: [] });
      metrics.get(mk).rows.push(r);
    }
    const metricList = [...metrics.values()];
    if (!metricList.some(m => m.key === state.selectedMetric)) {
      state.selectedMetric = metricList[0]?.key || "";
    }
    const pillsEl = $("stats-metric-pills");
    pillsEl.innerHTML = metricList.map(m =>
      `<button type="button" class="pill-btn ${m.key === state.selectedMetric ? "active" : ""}" data-mk="${escapeHtml(m.key)}">${escapeHtml(m.title)}</button>`
    ).join("");
    pillsEl.querySelectorAll("button[data-mk]").forEach(btn => {
      btn.addEventListener("click", () => {
        state.selectedMetric = btn.dataset.mk;
        pillsEl.querySelectorAll("button").forEach(x => x.classList.toggle("active", x === btn));
        renderGroupedStatChart($("stats-bar-chart"), metrics.get(state.selectedMetric)?.rows || [], groupBy);
      });
    });

    renderGroupedStatChart($("stats-bar-chart"), metrics.get(state.selectedMetric)?.rows || [], groupBy);

    // Server-side province coverage bars (zero 200-row truncation)
    renderRankedBars(
      $("stats-prov-bars"),
      (mapSummary.province_summary || []).map(p => ({
        label: `${PROVINCE_NAMES[p.code] || ("省码 " + p.code)} (${p.code})`,
        count: p.total,
      })),
      "当前筛选下无省级行政区记录"
    );

    renderCrossTable(rows, groupBy, params);
    renderDistributions(statsData.distributions || [], groupBy, params);
  } catch (err) {
    toast("加载统计分析失败：" + err.message, true);
  }
}

function drillDownToRecords({ mode, regionPrefix, sourceCode, disasterTypeCode, indicatorCode }) {
  $("filter-form").reset();
  state.recMode = mode || "all";
  state.recRecent = "";
  state.recMajor = disasterTypeCode ? disasterTypeCode[0] : "";
  $("rec-major-bar").querySelectorAll(".major-pill").forEach(b => b.classList.toggle("active", b.dataset.major === state.recMajor));
  $("rec-quick-bar").querySelectorAll(".pill-btn").forEach(b =>
    b.classList.toggle("active", b.dataset.mode === state.recMode && !b.dataset.recent));
  syncRecordSubtypeAndIndicator();
  const f = $("filter-form").elements;
  if (regionPrefix) f.region_prefix.value = regionPrefix;
  if (sourceCode) f.source_code.value = sourceCode;
  if (disasterTypeCode) f.disaster_type_code.value = disasterTypeCode;
  if (indicatorCode) f.indicator_code.value = indicatorCode;
  f.quality_status.value = "有效";
  toast("已溯源跳转至参与聚合的有效灾情明细");
  switchView("records");
}

function renderCrossTable(rows, groupBy, activeParams) {
  const thead = $("stats-cross-head");
  const tbody = $("stats-cross-body");
  if (!rows.length) {
    thead.innerHTML = "";
    tbody.innerHTML = `<tr><td class="empty-cell">当前筛选条件下无有效数值统计数据</td></tr>`;
    return;
  }
  const sources = [...new Set(rows.map(r => r.source))].sort();
  const matrix = new Map();
  for (const r of rows) {
    const rk = `${r.group}|${r.disaster_type}|${r.indicator}|${r.unit}|${r.aggregation}`;
    if (!matrix.has(rk)) {
      matrix.set(rk, {
        group: r.group, type: r.disaster_type, indicator: r.indicator,
        unit: r.unit, aggregation: r.aggregation, bySrc: new Map(),
      });
    }
    matrix.get(rk).bySrc.set(r.source, r);
  }

  const showGroupCol = groupBy !== "source";
  thead.innerHTML = `<tr>
    ${showGroupCol ? "<th>分组</th>" : ""}
    <th>灾情类别 / 指标</th>
    <th>聚合口径</th>
    ${sources.map(s => `<th>${escapeHtml(sourceName(s))}<small>来源 ${escapeHtml(s)}</small></th>`).join("")}
    <th>单位</th>
    <th>溯源</th>
  </tr>`;

  const entries = [...matrix.values()];
  tbody.innerHTML = entries.map((entry, idx) => `
    <tr>
      ${showGroupCol ? `<td><strong>${escapeHtml(formatGroupLabel(groupBy, entry.group))}</strong></td>` : ""}
      <td><strong>${escapeHtml(subtypeLabel(entry.type))}</strong><small>${escapeHtml(indicatorLabel(entry.type, entry.indicator))} (${entry.type}/${entry.indicator})</small></td>
      <td>${entry.aggregation === "MAX_AVG" ? '<span class="pill info">极值/均值</span>' : '<span class="pill">求和</span>'}</td>
      ${sources.map(s => {
        const cell = entry.bySrc.get(s);
        if (!cell) return `<td class="muted">—</td>`;
        if (cell.aggregation === "MAX_AVG") {
          return `<td><strong>最大 ${cell.max_value}</strong><small>最小 ${cell.min_value} · 均值 ${cell.avg_value}（${cell.record_count} 条）</small></td>`;
        }
        return `<td><strong>${cell.value}</strong><small>样本 ${cell.record_count} 条</small></td>`;
      }).join("")}
      <td>${escapeHtml(entry.unit)}</td>
      <td><button type="button" class="btn ghost sm" data-drill-idx="${idx}">溯源明细</button></td>
    </tr>`).join("");

  tbody.querySelectorAll("button[data-drill-idx]").forEach(btn => {
    btn.addEventListener("click", () => {
      const entry = entries[Number(btn.dataset.drillIdx)];
      const regPrefix = ["province", "city", "county"].includes(groupBy)
        ? entry.group
        : (activeParams.get("region_prefix") || "");
      drillDownToRecords({
        mode: activeParams.get("mode") || "all",
        regionPrefix: regPrefix,
        sourceCode: groupBy === "source" ? entry.group : "",
        disasterTypeCode: entry.type,
        indicatorCode: entry.indicator,
      });
    });
  });
}

function renderDistributions(distributions, groupBy, activeParams) {
  const host = $("stats-dist-grid");
  if (!distributions.length) {
    host.innerHTML = `<div class="empty-cell">当前筛选条件下暂无受灾程度或非数值枚举指标分布</div>`;
    return;
  }
  host.innerHTML = distributions.map((d, idx) => {
    const chips = Object.entries(d.counts || {}).map(([label, cnt]) =>
      `<span class="pill ${label === "特别严重" || label === "严重" ? "danger" : (label === "中等" ? "warn" : "info")}">${escapeHtml(label)}：${cnt} 条</span>`
    ).join("");
    return `<article class="dist-card">
      <div class="dist-card-head">
        <div>
          <strong>${escapeHtml(subtypeLabel(d.disaster_type))} · ${escapeHtml(indicatorLabel(d.disaster_type, d.indicator))}</strong>
          <small class="muted" style="display:block">${escapeHtml(formatGroupLabel(groupBy, d.group))} · ${escapeHtml(sourceName(d.source))}（共 ${d.record_count} 条）</small>
        </div>
        <button type="button" class="link-btn" data-dist-drill="${idx}">明细 →</button>
      </div>
      <div class="dist-chips">${chips}</div>
    </article>`;
  }).join("");
  host.querySelectorAll("button[data-dist-drill]").forEach(btn => {
    btn.addEventListener("click", () => {
      const d = distributions[Number(btn.dataset.distDrill)];
      drillDownToRecords({
        mode: activeParams.get("mode") || "all",
        regionPrefix: ["province", "city", "county"].includes(groupBy) ? d.group : (activeParams.get("region_prefix") || ""),
        sourceCode: d.source,
        disasterTypeCode: d.disaster_type,
        indicatorCode: d.indicator,
      });
    });
  });
}

$("stats-filter-form").addEventListener("submit", (e) => { e.preventDefault(); loadStatistics(); });

$("export-stats-csv").addEventListener("click", () => {
  const rows = state.statsPayload?.data || [];
  const dists = state.statsPayload?.distributions || [];
  if (!rows.length && !dists.length) { toast("暂无可导出的统计数据", true); return; }
  const header = ["分组", "来源码", "来源名称", "灾情类别", "指标", "聚合口径", "统计值/分布", "最小值", "均值", "单位", "样本数"];
  const lines = [header.join(",")];
  for (const r of rows) {
    lines.push([
      r.group, r.source, sourceName(r.source), subtypeLabel(r.disaster_type),
      indicatorLabel(r.disaster_type, r.indicator), r.aggregation,
      r.value, r.min_value ?? "", r.avg_value ?? "", r.unit, r.record_count ?? 1,
    ].map(v => `"${String(v).replaceAll('"', '""')}"`).join(","));
  }
  for (const d of dists) {
    const distText = Object.entries(d.counts || {}).map(([k, v]) => `${k}:${v}`).join("; ");
    lines.push([
      d.group, d.source, sourceName(d.source), subtypeLabel(d.disaster_type),
      indicatorLabel(d.disaster_type, d.indicator), "DISTRIBUTION",
      distText, "", "", "分布", d.record_count ?? 1,
    ].map(v => `"${String(v).replaceAll('"', '""')}"`).join(","));
  }
  const blob = new Blob(["\uFEFF" + lines.join("\n")], { type: "text/csv;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = "MSHD2.0-统计汇总.csv";
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
});

// =========================================================================
// 5. Situation Map View (Server-Side Province Coverage + Verified Pins)
// =========================================================================
async function loadMapView() {
  if (!state.mapInstance) {
    state.mapInstance = new SituationMap($("china-map-host"), {
      onPointClick: (recordId) => openDetailDrawer(recordId),
      onProvinceClick: (code2, name) => {
        $("filter-form").reset();
        $("filter-form").elements.region_prefix.value = code2;
        state.recMode = $("map-filter-form").elements.mode.value;
        state.recRecent = "";
        toast(`已定位 ${name}，跳转至灾情列表`);
        switchView("records");
      },
    });
  }
  const form = $("map-filter-form");
  const params = new URLSearchParams();
  for (const [k, v] of new FormData(form)) {
    if (String(v).trim()) params.set(k, String(v).trim());
  }
  try {
    const mapData = await api("/map?" + params.toString());
    state.mapInstance.render(mapData);

    const provListData = mapData.province_summary || [];
    $("map-matched").textContent = String(mapData.matched_count || 0);
    $("map-pinned").textContent = String((mapData.features || []).length);
    $("map-unmapped").textContent = String(mapData.unmapped_count || 0);
    $("map-prov-count").textContent = String(provListData.length);
    $("map-as-of").textContent = `数据快照时间：${formatTime(mapData.as_of)}（服务端全量统计；仅带坐标记录绘制点位）`;

    const pinList = $("map-pin-list");
    if (!(mapData.features || []).length) {
      pinList.innerHTML = `<li class="muted">当前无带经纬度坐标的记录。<br>可在「接入与异常校核 → 多媒体批量上传」上传带坐标记录点亮地图。</li>`;
    } else {
      pinList.innerHTML = mapData.features.map(f => {
        const [lon, lat] = f.geometry.coordinates;
        const p = f.properties;
        return `<li class="entity-item" data-pin-rid="${p.record_id}">
          <div><strong>#${p.record_id} · ${escapeHtml(p.region)}</strong><small>${lon.toFixed(3)}°E, ${lat.toFixed(3)}°N · ${escapeHtml(p.source)}</small></div>
          <span class="pill">详情</span>
        </li>`;
      }).join("");
      pinList.querySelectorAll("li[data-pin-rid]").forEach(li => {
        li.addEventListener("click", () => openDetailDrawer(Number(li.dataset.pinRid)));
      });
    }

    const provList = $("map-prov-list");
    if (!provListData.length) {
      provList.innerHTML = `<li class="muted">暂无行政区覆盖数据</li>`;
    } else {
      provList.innerHTML = provListData.map(st => `
        <li class="entity-item" data-prov-jump="${escapeHtml(st.code)}">
          <div><strong>${escapeHtml(PROVINCE_NAMES[st.code] || ("省码 " + st.code))}</strong><small>精确坐标 ${st.mapped} / 缺坐标 ${st.unmapped}</small></div>
          <strong>${st.total} 条</strong>
        </li>`).join("");
      provList.querySelectorAll("li[data-prov-jump]").forEach(li => {
        li.addEventListener("click", () => {
          $("filter-form").reset();
          $("filter-form").elements.region_prefix.value = li.dataset.provJump;
          state.recMode = $("map-filter-form").elements.mode.value;
          switchView("records");
        });
      });
    }
  } catch (err) {
    toast("加载态势地图失败：" + err.message, true);
  }
}

$("map-filter-form").addEventListener("submit", (e) => { e.preventDefault(); loadMapView(); });
$("map-reset-btn").addEventListener("click", () => state.mapInstance?.resetView());
$("map-focus-btn").addEventListener("click", () => state.mapInstance?.focusData());
$("map-zoom-in").addEventListener("click", () => state.mapInstance?.zoom(0.75));
$("map-zoom-out").addEventListener("click", () => state.mapInstance?.zoom(1.33));

// =========================================================================
// 6. External Data Outputs View (with Authorized media_ref Preview & JSON Download)
// =========================================================================
async function loadOutputsView() {
  try {
    const list = await api("/outputs?limit=50");
    const tbody = $("out-list-rows");
    if (!list.length) {
      tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">暂无历史输出请求，请在上方创建冻结快照</td></tr>`;
    } else {
      tbody.innerHTML = list.map(r => `
        <tr>
          <td><strong>${escapeHtml(r.request_no)}</strong></td>
          <td>${r.total_count} 条</td>
          <td>${r.acknowledged_batches}/${r.batch_count} 已确认${r.failed_batches ? ` · <span class="pill danger">${r.failed_batches} 失败</span>` : ""}</td>
          <td>${escapeHtml(formatTime(r.created_at))}</td>
          <td><button type="button" class="btn ghost sm" data-open-out="${escapeHtml(r.request_no)}">查看批次</button></td>
        </tr>`).join("");
      tbody.querySelectorAll("button[data-open-out]").forEach(b => {
        b.addEventListener("click", () => loadOutputDetail(b.dataset.openOut));
      });
      if (!state.activeOutputNo && list[0]) {
        loadOutputDetail(list[0].request_no);
      } else if (state.activeOutputNo) {
        loadOutputDetail(state.activeOutputNo);
      }
    }
  } catch (err) {
    toast("加载输出请求列表失败：" + err.message, true);
  }
}

async function loadOutputDetail(requestNo) {
  state.activeOutputNo = requestNo;
  setAlert("out-op-status", "");
  try {
    const data = await api("/outputs/" + encodeURIComponent(requestNo));
    $("out-detail-title").textContent = `快照 ${data.request_no}（共 ${data.total_count} 条）`;
    $("out-detail-sub").textContent = `创建时间 ${formatTime(data.request?.created_at)} · 每批上限 ${data.batch_size} 条`;
    const box = $("out-batches-box");
    if (!(data.batches || []).length) {
      box.innerHTML = `<p class="muted">该快照匹配 0 条记录，无需拉取批次。</p>`;
      return;
    }
    box.innerHTML = data.batches.map(b => `
      <div class="batch-card">
        <div class="batch-card-head">
          <strong>第 ${b.batch_no} 批（${b.item_count} 条 · 已尝试 ${b.attempts} 次）</strong>
          ${statusPill(b.state)}
        </div>
        <div class="muted">${b.sent_at ? "最近发送：" + formatTime(b.sent_at) : "尚未拉取"}${b.failure_reason ? " · 失败原因：" + escapeHtml(b.failure_reason) : ""}</div>
        <div class="batch-actions">
          <button type="button" class="btn primary sm" data-out-act="fetch" data-bno="${b.batch_no}" ${b.state === "FAILED" ? "disabled" : ""}>拉取数据</button>
          <button type="button" class="btn ghost sm" data-out-act="ack" data-bno="${b.batch_no}" ${b.state !== "SENT" ? "disabled" : ""}>确认接收 (ACK)</button>
          <button type="button" class="btn danger-ghost sm" data-out-act="fail" data-bno="${b.batch_no}" ${b.state !== "SENT" ? "disabled" : ""}>报告失败</button>
          <button type="button" class="btn ghost sm" data-out-act="retry" data-bno="${b.batch_no}" ${b.state !== "FAILED" ? "disabled" : ""}>幂等重试</button>
        </div>
      </div>`).join("");
    box.querySelectorAll("button[data-out-act]").forEach(btn => {
      btn.addEventListener("click", () => handleOutputAction(requestNo, Number(btn.dataset.bno), btn.dataset.outAct));
    });
  } catch (err) {
    setAlert("out-op-status", err.message, true);
  }
}

async function handleOutputAction(no, bno, act) {
  setAlert("out-op-status", "");
  const base = `/outputs/${encodeURIComponent(no)}/batches/${bno}`;
  try {
    if (act === "fetch") {
      const res = await api(base);
      state.lastOutputBatch = { requestNo: no, batchNo: bno, payload: res };
      $("out-payload-title").textContent = `快照 ${no} 第 ${bno} 批数据（${res.record_count} 条）`;
      $("out-media-preview").hidden = true;
      const rows = $("out-payload-rows");
      rows.innerHTML = (res.records || []).slice(0, 50).map((r, idx) => `
        <tr>
          <td class="code-cell">${escapeHtml(r.business_code)}</td>
          <td>${escapeHtml(r.region_name)}</td>
          <td>${escapeHtml(r.subtype_name + " / " + r.indicator_name)}</td>
          <td>${escapeHtml([r.indicator_value, r.unit].filter(Boolean).join(" ") || "—")}<small>v${r.version_no}</small></td>
          <td>${r.media_ref ? `<button type="button" class="btn ghost sm" data-out-media="${idx}">查看载体</button>` : "—"}</td>
        </tr>`).join("");
      rows.querySelectorAll("button[data-out-media]").forEach(btn => {
        btn.addEventListener("click", () => previewOutputMedia(res.records[Number(btn.dataset.outMedia)]));
      });
      $("out-payload-box").hidden = false;
      toast(`已拉取第 ${bno} 批（${res.record_count} 条）`);
    } else if (act === "fail") {
      await apiJson(base + "/fail", "POST", { reason: "演示/接收端报告处理失败" });
      toast(`第 ${bno} 批已标记失败`);
    } else {
      await apiJson(base + "/" + act, "POST", {});
      toast(act === "ack" ? `第 ${bno} 批已确认` : `第 ${bno} 批已重置为 READY`);
    }
    await loadOutputsView();
  } catch (err) {
    setAlert("out-op-status", err.message, true);
  }
}

async function previewOutputMedia(record) {
  const box = $("out-media-preview");
  if (state.outMediaUrl) { URL.revokeObjectURL(state.outMediaUrl); state.outMediaUrl = null; }
  box.hidden = false;
  box.innerHTML = `<div class="muted">正在经鉴权拉取载体引用 ${escapeHtml(record.media_ref)}…</div>`;
  box.scrollIntoView({ behavior: "smooth", block: "nearest" });
  try {
    const blob = await fetchMediaRefBlob(record.media_ref);
    const url = URL.createObjectURL(blob);
    state.outMediaUrl = url;
    const head = `<div class="sub-box-head" style="width:100%;margin-bottom:4px">
      <strong>授权载体预览 · ${escapeHtml(record.media_name)}</strong>
      <button type="button" class="btn ghost sm" id="close-out-media-btn">收起预览</button>
    </div>`;
    let contentHtml;
    if (blob.type.startsWith("image/")) {
      contentHtml = `<img src="${url}" alt="授权输出载体">`;
    } else if (blob.type.startsWith("audio/")) {
      contentHtml = `<audio src="${url}" controls style="width:100%"></audio>`;
    } else if (blob.type.startsWith("video/")) {
      contentHtml = `<video src="${url}" controls style="width:100%"></video>`;
    } else {
      contentHtml = `<pre>${escapeHtml(await blob.text())}</pre>`;
    }
    box.innerHTML = `${head}${contentHtml}<small class="muted">${escapeHtml(blob.type)} · ${escapeHtml(record.media_ref)}</small>`;
    $("close-out-media-btn").addEventListener("click", () => {
      box.hidden = true;
      if (state.outMediaUrl) { URL.revokeObjectURL(state.outMediaUrl); state.outMediaUrl = null; }
    });
    toast(`已加载授权载体：${record.media_name}`);
  } catch (err) {
    box.innerHTML = `<div class="alert error">${escapeHtml(err.message)}</div>`;
    toast("加载授权载体失败：" + err.message, true);
  }
}

$("download-out-json").addEventListener("click", () => {
  if (!state.lastOutputBatch) return;
  const { requestNo, batchNo, payload } = state.lastOutputBatch;
  const blob = new Blob([JSON.stringify(payload, null, 2)], { type: "application/json;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = `MSHD2.0-${requestNo}-batch-${batchNo}.json`;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
});

$("out-create-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const form = e.currentTarget;
  setAlert("out-create-status", "");
  try {
    const f = Object.fromEntries(new FormData(form));
    const filter = { mode: f.mode };
    for (const k of ["region_prefix", "source_code", "carrier_code", "disaster_type_code", "quality_status"]) {
      if (f[k] && String(f[k]).trim()) filter[k] = String(f[k]).trim();
    }
    const payload = { request_no: f.request_no.trim(), filter };
    if (f.receiver.trim()) payload.receiver = f.receiver.trim();
    const res = await apiJson("/outputs", "POST", payload);
    setAlert("out-create-status", `已创建快照 ${res.request_no}，共冻结 ${res.total_count} 条记录`);
    state.activeOutputNo = res.request_no;
    form.elements.request_no.value = newBatchId("OUT");
    await loadOutputsView();
  } catch (err) {
    setAlert("out-create-status", err.message, true);
  }
});
$("out-refresh-btn").addEventListener("click", loadOutputsView);
$("close-out-payload").addEventListener("click", () => {
  $("out-payload-box").hidden = true;
  $("out-media-preview").hidden = true;
});

// =========================================================================
// 7. Accounts & RBAC View (ADMIN)
// =========================================================================
async function loadAccountsView() {
  try {
    const list = await api("/accounts");
    const tbody = $("acc-rows");
    if (!list.length) {
      tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">尚未创建其他角色账户（当前仅内置系统管理员）</td></tr>`;
      return;
    }
    tbody.innerHTML = list.map((a, idx) => `
      <tr>
        <td><strong>${escapeHtml(a.username)}</strong></td>
        <td><span class="pill info">${escapeHtml(ROLE_LABELS[a.role] || a.role)}</span></td>
        <td>${escapeHtml(a.region_prefix || "不限")}</td>
        <td class="code-cell">${escapeHtml(a.event_code || "不限")}</td>
        <td>${a.enabled ? '<span class="pill">启用</span>' : '<span class="pill danger">已停用</span>'}</td>
        <td>${a.role === "ADMIN" ? '<span class="muted">引导管理员</span>' : `<button type="button" class="btn ghost sm" data-edit-acc="${idx}">编辑</button>`}</td>
      </tr>`).join("");
    tbody.querySelectorAll("button[data-edit-acc]").forEach(btn => {
      btn.addEventListener("click", () => {
        const a = list[Number(btn.dataset.editAcc)];
        const f = $("account-form").elements;
        f.username.value = a.username;
        f.password.value = "";
        f.role.value = a.role;
        f.region_prefix.value = a.region_prefix || "";
        f.event_code.value = a.event_code || "";
        f.enabled.value = String(Boolean(a.enabled));
        f.username.focus();
      });
    });
  } catch (err) {
    toast("加载账户失败：" + err.message, true);
  }
}

$("account-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const form = e.currentTarget;
  setAlert("acc-status", "");
  try {
    const f = Object.fromEntries(new FormData(form));
    const body = {
      role: f.role,
      region_prefix: f.region_prefix.trim(),
      event_code: f.event_code.trim(),
      enabled: f.enabled === "true",
    };
    if (f.password) body.password = f.password;
    await apiJson("/accounts/" + encodeURIComponent(f.username.trim()), "PUT", body);
    form.elements.password.value = "";
    setAlert("acc-status", `账户 ${f.username.trim()} 已保存，权限变更立即生效。`);
    loadAccountsView();
  } catch (err) {
    setAlert("acc-status", err.message, true);
  }
});
$("acc-refresh-btn").addEventListener("click", loadAccountsView);

// =========================================================================
// 8. Dictionary & Retention Policy View (ADMIN, with Rollback)
// =========================================================================
async function loadSystemView() {
  try {
    const policy = await api("/policy");
    $("window-badge").textContent = `实时窗口 · ${policy.live_days} 天`;
    $("dict-badge").textContent = `字典 v${policy.dictionary_version}`;
    $("policy-meta").textContent = `当前实时窗口：${policy.live_days} 天 ｜ 当前激活字典版本：v${policy.dictionary_version}`;
    $("policy-form").elements.live_days.value = policy.live_days;
    $("dict-rollback-v1-btn").disabled = Number(policy.dictionary_version) === 1;

    const relBox = $("dict-releases");
    const rels = policy.releases || [];
    if (!rels.length) {
      relBox.innerHTML = `<div class="release-card active"><div><strong>内置基础字典 v1（当前激活）</strong><div class="muted">包含 MSHD 2.0 全部标准来源、载体、灾情大类/子类与指标</div></div></div>`;
    } else {
      relBox.innerHTML = rels.map(r => {
        const entries = (r.entries || []).map(it =>
          `<span class="pill muted-pill">${escapeHtml(it.type)}:${escapeHtml(it.code)} → ${escapeHtml(it.label)}</span>`
        ).join("");
        return `<div class="release-card ${r.active ? "active" : ""}">
          <div>
            <strong>字典 v${r.version} ${r.active ? "（当前激活）" : ""}</strong>
            <span class="muted"> · 基于 v${r.base_version ?? 1} · 发布于 ${escapeHtml(formatTime(r.published_at))}</span>
            <div class="release-entries">${entries}</div>
          </div>
          <button type="button" class="btn ghost sm" data-dict-rollback="${r.version}" ${r.active ? "disabled" : ""}>切换 / 回退至此版本</button>
        </div>`;
      }).join("");
      relBox.querySelectorAll("button[data-dict-rollback]").forEach(btn => {
        btn.addEventListener("click", () => rollbackDictionary(Number(btn.dataset.dictRollback)));
      });
    }
  } catch (err) {
    toast("加载系统配置失败：" + err.message, true);
  }
}

async function rollbackDictionary(targetVersion) {
  setAlert("dict-status", "");
  try {
    const res = await apiJson("/dictionaries/rollback", "POST", { target_version: targetVersion });
    setAlert("dict-status", `已将当前生效字典由 v${res.previous_version} 切换为 v${res.active_version}（历史记录保留原字典版本）。`);
    await refreshDynamicDictionary();
    await loadSystemView();
  } catch (err) {
    setAlert("dict-status", err.message, true);
  }
}

$("dict-rollback-v1-btn").addEventListener("click", () => rollbackDictionary(1));

$("policy-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  setAlert("policy-status", "");
  try {
    const days = Number(e.currentTarget.elements.live_days.value);
    const res = await apiJson("/policy", "PUT", { live_days: days });
    setAlert("policy-status", `实时窗口已由 ${res.previous_days} 天调整为 ${res.live_days} 天，影响记录 ${res.affected_count} 条，即时激活归档 ${res.reactivated_count || 0} 条。`);
    loadSystemView();
  } catch (err) {
    setAlert("policy-status", err.message, true);
  }
});

$("run-archive-btn").addEventListener("click", async () => {
  setAlert("policy-status", "");
  try {
    const res = await apiJson("/archive/run", "POST", {});
    setAlert("policy-status", `手动归档执行完成，本次新归档 ${res.archived_count} 条超窗记录。`);
    loadSystemView();
  } catch (err) {
    setAlert("policy-status", err.message, true);
  }
});

$("dict-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  const form = e.currentTarget;
  setAlert("dict-status", "");
  try {
    const f = Object.fromEntries(new FormData(form));
    const res = await apiJson("/dictionaries/releases", "POST", { entries: [f] });
    setAlert("dict-status", `字典新版本 v${res.version} 发布成功（历史记录保留旧字典名称，前端筛选已同步刷新）。`);
    form.reset();
    await refreshDynamicDictionary();
    await loadSystemView();
  } catch (err) {
    setAlert("dict-status", err.message, true);
  }
});

$("sys-refresh-btn").addEventListener("click", loadSystemView);

// =========================================================================
// Global Detail Drawer (with Historical Version Switch & Media Playback)
// =========================================================================
async function openDetailDrawer(recordId) {
  setAlert("drawer-op-status", "");
  $("drawer-backdrop").hidden = false;
  $("drawer-title").textContent = `加载记录 #${recordId}…`;
  try {
    const [detail, versions] = await Promise.all([
      api(`/records/${recordId}`),
      api(`/records/${recordId}/versions`),
    ]);
    state.drawerRecord = detail;
    state.drawerVersions = versions || [];
    renderDrawerVersion(detail);
  } catch (err) {
    toast("打开记录详情失败：" + err.message, true);
    closeDrawer();
  }
}

function renderDrawerVersion(viewItem) {
  const current = state.drawerRecord;
  const isHistorical = viewItem.version_no !== current.version_no;
  state.drawerViewingVersion = viewItem.version_no;

  $("drawer-title").textContent = `灾情记录 #${current.record_id} · v${viewItem.version_no}${isHistorical ? "（历史快照）" : ""}`;
  $("drawer-sub").textContent = `${viewItem.region_name} · ${viewItem.major_name}/${viewItem.subtype_name} · ${viewItem.indicator_name}`;

  $("drawer-version-banner").hidden = !isHistorical;
  if (isHistorical) {
    $("drawer-version-banner-text").textContent = `正在查看历史版本 v${viewItem.version_no}（当前最新版本为 v${current.version_no}）`;
  }

  const code = viewItem.business_code || "";
  $("drawer-anatomy").innerHTML = `
    <div class="seg seg-region"><code>${escapeHtml(code.slice(0, 12))}</code><span>地区码 · 12 位</span><em>${escapeHtml(viewItem.region_name)}</em></div>
    <div class="seg seg-time"><code>${escapeHtml(code.slice(12, 26))}</code><span>发震时刻 · 14 位</span><em>${escapeHtml(formatTime(viewItem.quake_time))}</em></div>
    <div class="seg seg-source"><code>${escapeHtml(code.slice(26, 29))}</code><span>来源码 · 3 位</span><em>${escapeHtml(viewItem.source_name)}</em></div>
    <div class="seg seg-carrier"><code>${escapeHtml(code.slice(29, 30))}</code><span>载体码 · 1 位</span><em>${escapeHtml(viewItem.carrier_name)}</em></div>
    <div class="seg seg-disaster"><code>${escapeHtml(code.slice(30, 36))}</code><span>灾情码 · 6 位</span><em>${escapeHtml(viewItem.subtype_name)} · ${escapeHtml(viewItem.indicator_name)}</em></div>`;

  const coordsText = viewItem.latitude != null && viewItem.longitude != null
    ? `${viewItem.longitude}°E, ${viewItem.latitude}°N（${viewItem.coordinate_source || "已标注"}）`
    : "无精确坐标（仅行政区归属）";

  $("drawer-attrs").innerHTML = [
    ["版本状态", `v${viewItem.version_no} · ${statusPill(viewItem.quality_status)} ${current.archived ? '<span class="pill muted-pill">已归档</span>' : '<span class="pill info">活跃</span>'}`],
    ["指标值与单位", `<strong>${escapeHtml([viewItem.indicator_value, viewItem.unit].filter(Boolean).join(" ") || "—")}</strong>`],
    ["原始录入描述", escapeHtml(viewItem.original_description || "—")],
    ["时效时间", `${escapeHtml(formatTime(viewItem.effective_at))}（依据：${escapeHtml(viewItem.effective_time_basis || "接收")}）`],
    ["字典版本", `v${viewItem.dictionary_version || 1}`],
    ["位置坐标", escapeHtml(coordsText)],
    ["事件编号", `<code>${escapeHtml(viewItem.event_id || code.slice(0, 26))}</code>`],
  ].map(([k, v]) => `<dt>${k}</dt><dd>${v}</dd>`).join("");

  const cf = $("drawer-correct-form").elements;
  cf.indicator_value.value = current.indicator_value || "";
  cf.unit.value = current.unit || "";
  cf.reason.value = "";
  $("drawer-restore-btn").hidden = !current.archived;

  renderDrawerMedia(current.record_id, viewItem);

  const vBox = $("drawer-versions");
  vBox.innerHTML = state.drawerVersions.map((v, idx) => {
    const corr = v.correction;
    const meta = corr
      ? `纠错/补正 · 操作者：${escapeHtml(corr.operator || "—")} · 原因：${escapeHtml(corr.reason || "—")}`
      : `原始报送 · 时效依据：${escapeHtml(v.effective_time_basis || "接收")}`;
    const sel = v.version_no === state.drawerViewingVersion ? " selected" : "";
    return `<div class="v-card${sel}" data-ver-idx="${idx}">
      <div class="v-head"><span>v${v.version_no} ${v.version_no === current.version_no ? "(当前)" : "(历史)"}</span>${statusPill(v.quality_status)}</div>
      <div>值：<strong>${escapeHtml([v.indicator_value, v.unit].filter(Boolean).join(" ") || (v.media_name || "—"))}</strong></div>
      <div class="muted">${meta} · ${escapeHtml(formatTime(v.effective_at))}</div>
    </div>`;
  }).join("");
  vBox.querySelectorAll(".v-card[data-ver-idx]").forEach(card => {
    card.addEventListener("click", () => {
      const target = state.drawerVersions[Number(card.dataset.verIdx)];
      if (target) renderDrawerVersion(target);
    });
  });
}

$("drawer-back-current-btn").addEventListener("click", () => {
  if (state.drawerRecord) renderDrawerVersion(state.drawerRecord);
});

async function renderDrawerMedia(recordId, viewItem) {
  const box = $("drawer-media-box");
  if (state.drawerMediaUrl) {
    URL.revokeObjectURL(state.drawerMediaUrl);
    state.drawerMediaUrl = null;
  }
  if (!viewItem.media_name) {
    box.innerHTML = viewItem.carrier_code === "0"
      ? `<div class="muted">文字载体记录（原录入：<strong>${escapeHtml(viewItem.original_description || [viewItem.indicator_value, viewItem.unit].filter(Boolean).join(" "))}</strong>）</div>`
      : `<div class="muted">该版本（v${viewItem.version_no}）未关联可读媒体附件</div>`;
    return;
  }
  box.innerHTML = `<div class="muted">正在经鉴权加载 v${viewItem.version_no} 媒体附件 ${escapeHtml(viewItem.media_name)}…</div>`;
  try {
    const blob = await fetchMediaBlob(recordId, viewItem.version_no);
    const url = URL.createObjectURL(blob);
    state.drawerMediaUrl = url;
    if (blob.type.startsWith("image/")) {
      box.innerHTML = `<img src="${url}" alt="灾情图像附件"><small class="muted">v${viewItem.version_no} · ${escapeHtml(viewItem.media_name)} (${escapeHtml(blob.type)})</small>`;
    } else if (blob.type.startsWith("audio/")) {
      box.innerHTML = `<audio src="${url}" controls></audio><small class="muted">v${viewItem.version_no} · ${escapeHtml(viewItem.media_name)}</small>`;
    } else if (blob.type.startsWith("video/")) {
      box.innerHTML = `<video src="${url}" controls></video><small class="muted">v${viewItem.version_no} · ${escapeHtml(viewItem.media_name)}</small>`;
    } else {
      const txt = await blob.text();
      box.innerHTML = `<pre>${escapeHtml(txt)}</pre><small class="muted">v${viewItem.version_no} · ${escapeHtml(viewItem.media_name)}</small>`;
    }
  } catch (err) {
    box.innerHTML = `<div class="alert error">${escapeHtml(err.message)}</div>`;
  }
}

function closeDrawer() {
  $("drawer-backdrop").hidden = true;
  if (state.drawerMediaUrl) {
    URL.revokeObjectURL(state.drawerMediaUrl);
    state.drawerMediaUrl = null;
  }
}

$("close-drawer-btn").addEventListener("click", closeDrawer);
$("drawer-backdrop").addEventListener("click", (e) => { if (e.target === e.currentTarget) closeDrawer(); });

$("drawer-correct-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  if (!state.drawerRecord) return;
  setAlert("drawer-op-status", "");
  try {
    const f = Object.fromEntries(new FormData(e.currentTarget));
    await apiJson(`/records/${state.drawerRecord.record_id}/corrections`, "POST", {
      base_version: state.drawerRecord.version_no,
      indicator_value: f.indicator_value.trim(),
      unit: f.unit.trim(),
      reason: f.reason.trim(),
    });
    toast("纠错成功，已生成新版本");
    await openDetailDrawer(state.drawerRecord.record_id);
    if (state.view === "records") loadRecords(state.recPage);
    if (state.view === "overview") loadOverview();
  } catch (err) {
    setAlert("drawer-op-status", err.message, true);
  }
});

$("drawer-restore-btn").addEventListener("click", async () => {
  if (!state.drawerRecord) return;
  setAlert("drawer-op-status", "");
  try {
    await apiJson(`/records/${state.drawerRecord.record_id}/restore`, "POST", {});
    toast("归档记录已恢复（保留原时效时间）");
    await openDetailDrawer(state.drawerRecord.record_id);
    if (state.view === "records") loadRecords(state.recPage);
  } catch (err) {
    setAlert("drawer-op-status", err.message, true);
  }
});

// =========================================================================
// Exception Repair Modal
// =========================================================================
function openRepairModal(entry) {
  state.repairTarget = entry;
  const orig = entry.original || {};
  const out = entry.outcome || {};
  $("repair-sub").textContent = `批次 ${entry.request_no} · 第 ${entry.line_no} 行`;
  $("repair-error-box").innerHTML = (out.errors || [])
    .map(e => `<strong>${escapeHtml(e.segment)}</strong>：${escapeHtml(e.reason)}（${escapeHtml(e.hint || "")}）`)
    .join("<br>") || "校验异常";
  $("repair-original-json").textContent = JSON.stringify(orig, null, 2);

  const f = $("repair-form").elements;
  f.business_code.value = typeof orig.business_code === "string" ? orig.business_code : "";
  let initVal = orig.indicator_value || "";
  let initUnit = orig.unit || "";
  if (!initVal && typeof orig.description === "string") {
    const m = orig.description.trim().match(/^([+-]?[0-9]+(?:\.[0-9]+)?)\s*(\S.*)?$/);
    if (m) { initVal = m[1]; initUnit = initUnit || (m[2] || ""); }
    else { initVal = orig.description.trim(); }
  }
  f.indicator_value.value = initVal;
  f.unit.value = initUnit;
  f.reason.value = "";
  setAlert("repair-status", "");
  $("repair-backdrop").hidden = false;
}

function closeRepairModal() {
  $("repair-backdrop").hidden = true;
  state.repairTarget = null;
}

$("close-repair-btn").addEventListener("click", closeRepairModal);
$("cancel-repair-btn").addEventListener("click", closeRepairModal);
$("repair-backdrop").addEventListener("click", (e) => { if (e.target === e.currentTarget) closeRepairModal(); });

$("repair-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  if (!state.repairTarget) return;
  setAlert("repair-status", "");
  try {
    const f = Object.fromEntries(new FormData(e.currentTarget));
    const { request_no, line_no } = state.repairTarget;
    const res = await apiJson(
      `/ingest/requests/${encodeURIComponent(request_no)}/items/${line_no}/repair`,
      "POST",
      {
        business_code: f.business_code.trim(),
        indicator_value: f.indicator_value.trim(),
        unit: f.unit.trim(),
        reason: f.reason.trim(),
      }
    );
    toast(`补正通过：已入库记录 #${res.record_id}`);
    closeRepairModal();
    loadIngestDashboard();
  } catch (err) {
    setAlert("repair-status", err.message, true);
  }
});

window.addEventListener("keydown", (e) => {
  if (e.key === "Escape") {
    closeDrawer();
    closeRepairModal();
    ops.closeRegionPicker();
  }
});
