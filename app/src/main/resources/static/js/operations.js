// MSHD 2.0 v3.0 operations modules: Codec Workbench, 5-Level Region Picker, M11 Audit Search, M12 Backup & Restore
import {
  api, apiJson, catalogState, downloadAuthorizedFile, escapeHtml, formatBytes, formatTime,
} from "./api.js?v=3.0.0";

const $ = (id) => document.getElementById(id);

export function createOperationsController({ toast, setAlert, statusPill, onSendToApiIngest, onAfterRestore }) {
  const opsState = {
    auditPage: 1,
    auditTotal: 0,
    auditSize: 20,
    pickerTargetInput: null,
    pickerSelectedCode: "",
    pickerSelectedName: "",
    codecBuiltCode: "",
  };

  // =========================================================================
  // 1. 5-Level Region Cascade & Search Modal (supports 589k region_code.xls)
  // =========================================================================
  async function loadCascadeLevel(prefixSelects, levelIdx, parentCode) {
    const levels = ["province", "city", "county", "town", "village"];
    for (let i = levelIdx; i < prefixSelects.length; i++) {
      prefixSelects[i].innerHTML = `<option value="">-- 选择${["省/直辖市", "地级市", "区县", "乡镇/街道", "村/社区"][i]} --</option>`;
      prefixSelects[i].disabled = i > levelIdx;
    }
    if (levelIdx > 0 && !parentCode) return [];
    const items = await api("/regions/children?parent=" + encodeURIComponent(parentCode || ""));
    const sel = prefixSelects[levelIdx];
    sel.disabled = false;
    sel.innerHTML = `<option value="">-- 选择${["省/直辖市", "地级市", "区县", "乡镇/街道", "村/社区"][levelIdx]} (${items.length}) --</option>`
      + items.map(it => `<option value="${escapeHtml(it.code)}" data-full="${escapeHtml(it.full_name)}">${escapeHtml(it.name)} (${escapeHtml(it.code)})</option>`).join("");
    return items;
  }

  function wireCascade(selectIds, onSelected) {
    const selects = selectIds.map(id => $(id));
    selects.forEach((sel, idx) => {
      sel.addEventListener("change", async () => {
        const val = sel.value;
        const opt = sel.selectedOptions[0];
        const full = opt?.dataset?.full || "";
        if (val) {
          onSelected(val, full);
          if (idx < selects.length - 1) {
            try {
              await loadCascadeLevel(selects, idx + 1, val);
            } catch (err) {
              toast("加载下级行政区失败：" + err.message, true);
            }
          }
        } else {
          // Clear downstream levels and revert to parent if available
          for (let j = idx + 1; j < selects.length; j++) {
            selects[j].innerHTML = `<option value="">-- 请先选上级 --</option>`;
            selects[j].disabled = true;
          }
          const parentSel = idx > 0 ? selects[idx - 1] : null;
          onSelected(parentSel?.value || "", parentSel?.selectedOptions[0]?.dataset?.full || "");
        }
      });
    });
    return {
      init: () => loadCascadeLevel(selects, 0, ""),
    };
  }

  const pickerCascade = wireCascade(
    ["rp-prov", "rp-city", "rp-county", "rp-town", "rp-village"],
    (code, full) => {
      opsState.pickerSelectedCode = code;
      opsState.pickerSelectedName = full;
      $("rp-selected").textContent = code ? `${code} · ${full}` : "尚未选择（支持选择任意 2/4/6/9/12 位层级）";
    }
  );

  function openRegionPicker(targetInput) {
    opsState.pickerTargetInput = targetInput;
    opsState.pickerSelectedCode = targetInput.value.trim();
    opsState.pickerSelectedName = "";
    $("rp-search-input").value = "";
    $("rp-search-results").innerHTML = "";
    $("rp-search-results").hidden = true;
    $("rp-selected").textContent = opsState.pickerSelectedCode
      ? `当前已填：${opsState.pickerSelectedCode}`
      : "尚未选择（支持选择任意 2/4/6/9/12 位层级）";
    $("region-picker-backdrop").hidden = false;
    pickerCascade.init().catch(err => toast("加载地区字典失败：" + err.message, true));
  }

  function closeRegionPicker() {
    $("region-picker-backdrop").hidden = true;
    opsState.pickerTargetInput = null;
  }

  $("close-rp-btn").addEventListener("click", closeRegionPicker);
  $("cancel-rp-btn").addEventListener("click", closeRegionPicker);
  $("region-picker-backdrop").addEventListener("click", (e) => {
    if (e.target === e.currentTarget) closeRegionPicker();
  });

  $("rp-search-btn").addEventListener("click", async () => {
    const q = $("rp-search-input").value.trim();
    const box = $("rp-search-results");
    if (!q) { box.hidden = true; return; }
    try {
      const items = await api("/regions/search?limit=30&q=" + encodeURIComponent(q));
      if (!items.length) {
        box.innerHTML = `<div class="empty-cell">未找到匹配的行政区</div>`;
      } else {
        box.innerHTML = items.map(it => `
          <button type="button" class="search-result-row" data-code="${escapeHtml(it.code)}" data-full="${escapeHtml(it.full_name)}">
            <span><strong>${escapeHtml(it.full_name || it.name)}</strong></span>
            <code>${escapeHtml(it.code)}</code>
          </button>`).join("");
        box.querySelectorAll("button[data-code]").forEach(b => {
          b.addEventListener("click", () => {
            opsState.pickerSelectedCode = b.dataset.code;
            opsState.pickerSelectedName = b.dataset.full;
            $("rp-selected").textContent = `${b.dataset.code} · ${b.dataset.full}`;
          });
        });
      }
      box.hidden = false;
    } catch (err) {
      toast("行政区搜索失败：" + err.message, true);
    }
  });

  $("rp-search-input").addEventListener("keydown", (e) => {
    if (e.key === "Enter") { e.preventDefault(); $("rp-search-btn").click(); }
  });

  $("apply-rp-btn").addEventListener("click", () => {
    if (opsState.pickerTargetInput) {
      opsState.pickerTargetInput.value = opsState.pickerSelectedCode;
      opsState.pickerTargetInput.dispatchEvent(new Event("input", { bubbles: true }));
      opsState.pickerTargetInput.dispatchEvent(new Event("change", { bubbles: true }));
    }
    closeRegionPicker();
  });

  // =========================================================================
  // 2. Integrated 36-Digit Codec Workbench (Assemble + Live Decode/Validate)
  // =========================================================================
  const codecCascade = wireCascade(
    ["cd-prov", "cd-city", "cd-county", "cd-town", "cd-village"],
    (code, full) => {
      if (code.length === 12) {
        $("cd-region-code").value = code;
        $("cd-region-hint").textContent = full;
      } else if (code) {
        $("cd-region-hint").textContent = `已选 ${full}（请继续选至 12 位村/社区级）`;
      }
      refreshAssembledCode();
    }
  );

  function populateCodecSelects() {
    const srcSel = $("cd-source");
    const prevSrc = srcSel.value || "101";
    srcSel.innerHTML = Object.entries(catalogState.sources)
      .sort((a, b) => a[0].localeCompare(b[0]))
      .map(([k, v]) => `<option value="${escapeHtml(k)}">${escapeHtml(k)} · ${escapeHtml(v)}</option>`).join("");
    srcSel.value = catalogState.sources[prevSrc] ? prevSrc : "101";

    const carSel = $("cd-carrier");
    const prevCar = carSel.value || "0";
    carSel.innerHTML = Object.entries(catalogState.carriers)
      .sort((a, b) => a[0].localeCompare(b[0]))
      .map(([k, v]) => `<option value="${escapeHtml(k)}">${escapeHtml(k)} · ${escapeHtml(v)}</option>`).join("");
    carSel.value = prevCar;

    const majSel = $("cd-major");
    const prevMaj = majSel.value || "3";
    majSel.innerHTML = Object.entries(catalogState.majors)
      .sort((a, b) => a[0].localeCompare(b[0]))
      .map(([k, v]) => `<option value="${escapeHtml(k)}">${escapeHtml(k)} · ${escapeHtml(v)}</option>`).join("");
    majSel.value = prevMaj;
    syncCodecSubtypesAndIndicators();
  }

  function syncCodecSubtypesAndIndicators() {
    const major = $("cd-major").value || "3";
    const subSel = $("cd-subtype");
    const indSel = $("cd-indicator");
    const subs = catalogState.subtypes[major] || [];
    const inds = catalogState.indicators[major] || [];
    subSel.innerHTML = subs.map(s => `<option value="${escapeHtml(s.code)}">${escapeHtml(s.code)} · ${escapeHtml(s.name)}</option>`).join("");
    indSel.innerHTML = inds.map(i => `<option value="${escapeHtml(i.code)}" data-kind="${escapeHtml(i.kind)}" data-units="${escapeHtml((i.units || []).join(","))}">${escapeHtml(i.code)} · ${escapeHtml(i.name)}</option>`).join("");
    updateIndicatorHint();
    refreshAssembledCode();
  }

  function updateIndicatorHint() {
    const opt = $("cd-indicator").selectedOptions[0];
    if (!opt) return;
    const kind = opt.dataset.kind || "";
    const units = opt.dataset.units || "";
    const hint = kind === "LEVEL"
      ? `程度枚举：${catalogState.levels.join(" / ")}`
      : (units ? `适用单位：${units.replaceAll(",", " / ")}` : "文本描述型指标");
    $("cd-value-hint").textContent = hint;
  }

  function formatQuake14(val) {
    if (!val) return "20210522020400";
    const digits = val.replace(/[^0-9]/g, "");
    if (digits.length === 14) return digits;
    if (digits.length === 12) return digits + "00";
    return digits.padEnd(14, "0").slice(0, 14);
  }

  function refreshAssembledCode() {
    const reg = ($("cd-region-code").value || "").trim();
    const quake14 = formatQuake14($("cd-quake-time").value);
    const src = $("cd-source").value || "101";
    const car = $("cd-carrier").value || "0";
    const sub = $("cd-subtype").value || "302";
    const ind = $("cd-indicator").value || "001";
    const code = reg + quake14 + src + car + sub + ind;
    opsState.codecBuiltCode = code;
    $("cd-assembled-code").textContent = code || "请选择 12 位行政区码生成 36 位一体化编码";
    $("cd-built-len").textContent = `${code.length} / 36 位`;
  }

  async function loadCodecView() {
    $("cd-dict-meta").textContent = `当前字典版本：v${catalogState.version} · 已加载 ${catalogState.regionCount.toLocaleString("zh-CN")} 条 12 位行政区编码`;
    populateCodecSelects();
    if (!$("cd-region-code").value) {
      $("cd-region-code").value = "632626200206";
      $("cd-region-hint").textContent = "青海省 果洛藏族自治州 玛多县 黄河乡 果洛新村（标准样例）";
    }
    if (!$("cd-quake-time").value) {
      $("cd-quake-time").value = "2021-05-22T02:04:00";
    }
    refreshAssembledCode();
    codecCascade.init().catch(() => {});
  }

  $("cd-major").addEventListener("change", syncCodecSubtypesAndIndicators);
  $("cd-indicator").addEventListener("change", () => { updateIndicatorHint(); refreshAssembledCode(); });
  ["cd-region-code", "cd-quake-time", "cd-source", "cd-carrier", "cd-subtype"].forEach(id => {
    $(id).addEventListener("input", refreshAssembledCode);
    $(id).addEventListener("change", refreshAssembledCode);
  });

  $("cd-region-search-btn").addEventListener("click", async () => {
    const q = $("cd-region-search").value.trim();
    const box = $("cd-region-results");
    if (!q) { box.hidden = true; return; }
    try {
      const items = await api("/regions/search?limit=25&q=" + encodeURIComponent(q));
      const villages = items.filter(it => it.code.length === 12);
      const list = villages.length ? villages : items;
      box.innerHTML = list.length ? list.map(it => `
        <button type="button" class="search-result-row" data-code="${escapeHtml(it.code)}" data-full="${escapeHtml(it.full_name)}">
          <span><strong>${escapeHtml(it.full_name || it.name)}</strong></span>
          <code>${escapeHtml(it.code)}</code>
        </button>`).join("") : `<div class="empty-cell">未匹配到行政区</div>`;
      box.querySelectorAll("button[data-code]").forEach(b => {
        b.addEventListener("click", () => {
          $("cd-region-code").value = b.dataset.code;
          $("cd-region-hint").textContent = b.dataset.full + (b.dataset.code.length < 12 ? "（不足 12 位，可继续下钻）" : "");
          box.hidden = true;
          refreshAssembledCode();
        });
      });
      box.hidden = false;
    } catch (err) {
      toast("地区搜索失败：" + err.message, true);
    }
  });

  $("cd-copy-btn").addEventListener("click", async () => {
    if (!opsState.codecBuiltCode) return;
    try {
      await navigator.clipboard.writeText(opsState.codecBuiltCode);
      toast("已复制 36 位一体化编码");
    } catch {
      toast("编码：" + opsState.codecBuiltCode);
    }
  });

  $("cd-validate-built-btn").addEventListener("click", () => {
    $("cd-inspect-code").value = opsState.codecBuiltCode;
    $("cd-inspect-desc").value = $("cd-description").value.trim();
    runCodecInspect();
  });

  $("cd-send-api-btn").addEventListener("click", () => {
    if (onSendToApiIngest) {
      onSendToApiIngest(opsState.codecBuiltCode, $("cd-description").value.trim() || "500平方米");
    }
  });

  async function runCodecInspect() {
    const code = $("cd-inspect-code").value.trim();
    const desc = $("cd-inspect-desc").value.trim();
    setAlert("cd-inspect-alert", "");
    try {
      const payload = { business_code: code };
      if (desc) payload.description = desc;
      const res = await apiJson("/codec/inspect", "POST", payload);
      renderInspectResult(res);
    } catch (err) {
      setAlert("cd-inspect-alert", err.message, true);
    }
  }

  function renderInspectResult(res) {
    const host = $("cd-inspect-result");
    const statusBadge = statusPill(res.status);
    const segs = res.segments;
    const dec = res.decoded;
    const parts = res.region_parts || {};
    const errs = res.errors || [];

    let html = `<div class="sub-box-head">
      <strong>检验结论：${statusBadge}（字典 v${res.dictionary_version}）</strong>
      <code class="muted">${escapeHtml(res.business_code || "")}</code>
    </div>`;

    if (segs && dec) {
      html += `
        <div class="code-segments mini" style="margin:10px 0">
          <div class="seg seg-region"><code>${escapeHtml(segs.region)}</code><span>地区 12 位</span><em>${escapeHtml(dec.region_name)}</em></div>
          <div class="seg seg-time"><code>${escapeHtml(segs.quake_time)}</code><span>发震时刻 14 位</span><em>${escapeHtml(formatTime(dec.quake_time))}</em></div>
          <div class="seg seg-source"><code>${escapeHtml(segs.source)}</code><span>来源 3 位</span><em>${escapeHtml(dec.source_name)}</em></div>
          <div class="seg seg-carrier"><code>${escapeHtml(segs.carrier)}</code><span>载体 1 位</span><em>${escapeHtml(dec.carrier_name)}</em></div>
          <div class="seg seg-disaster"><code>${escapeHtml(segs.disaster)}</code><span>灾情 6 位</span><em>${escapeHtml(dec.major_name)}/${escapeHtml(dec.subtype_name)} · ${escapeHtml(dec.indicator_name)}</em></div>
        </div>
        <dl class="attr-list" style="margin-top:10px">
          <dt>五级行政区</dt><dd>${escapeHtml([parts.province, parts.city, parts.county, parts.town, parts.village].filter(Boolean).join(" / ") || dec.region_name)}</dd>
          <dt>语义还原句</dt><dd>${escapeHtml(dec.region_name)}（${escapeHtml(formatTime(dec.quake_time))}）来自「${escapeHtml(dec.source_name)}」的${escapeHtml(dec.carrier_name)}灾情：${escapeHtml(dec.major_name)}-${escapeHtml(dec.subtype_name)}（${escapeHtml(dec.indicator_name)}）</dd>
          <dt>拆解指标值</dt><dd><strong>${escapeHtml([dec.indicator_value, dec.unit].filter(Boolean).join(" ") || "（仅载体或未填指标值）")}</strong></dd>
        </dl>`;
    }
    if (errs.length) {
      html += `<div class="alert error" style="margin-top:8px">${errs.map(e =>
        `<strong>[${escapeHtml(e.segment)}]</strong> ${escapeHtml(e.reason)}（建议：${escapeHtml(e.hint || "")}）`).join("<br>")}</div>`;
    }
    host.innerHTML = html;
    host.hidden = false;
  }

  $("cd-inspect-form").addEventListener("submit", (e) => {
    e.preventDefault();
    runCodecInspect();
  });

  document.querySelectorAll("[data-codec-preset]").forEach(btn => {
    btn.addEventListener("click", () => {
      const p = btn.dataset.codecPreset;
      if (p === "valid") {
        $("cd-inspect-code").value = "632626200206202105220204001010302001";
        $("cd-inspect-desc").value = "500平方米";
      } else if (p === "review") {
        $("cd-inspect-code").value = "632626200206202105220204001010203001";
        $("cd-inspect-desc").value = "500平方米";
      } else if (p === "short") {
        $("cd-inspect-code").value = "63262620020620210522020400101030200";
        $("cd-inspect-desc").value = "300平方米";
      }
      runCodecInspect();
    });
  });

  // =========================================================================
  // 3. M11 Dedicated Audit Log Search & Export (FR-18 / NFR-05 / AC-18)
  // =========================================================================
  function buildAuditParams(page) {
    const form = $("audit-search-form");
    const params = new URLSearchParams();
    for (const [k, v] of new FormData(form)) {
      if (String(v).trim()) params.set(k, String(v).trim());
    }
    params.set("page", String(page));
    params.set("size", String(opsState.auditSize));
    return params;
  }

  async function loadAuditView(page = 1) {
    try {
      const params = buildAuditParams(page);
      const data = await api("/audit/events?" + params.toString());
      opsState.auditPage = data.page;
      opsState.auditTotal = data.total;

      const chips = $("audit-summary-chips");
      chips.innerHTML = (data.action_counts || []).slice(0, 10).map(c =>
        `<span class="stat-chip"><strong>${escapeHtml(c.action)}</strong><span>${c.count}</span></span>`
      ).join("") || `<span class="muted">暂无审计统计</span>`;

      $("audit-page-info").textContent = `共 ${data.total} 条审计记录 · 第 ${data.page} / ${Math.max(1, Math.ceil(data.total / opsState.auditSize))} 页`;
      $("audit-prev").disabled = data.page <= 1;
      $("audit-next").disabled = data.page * opsState.auditSize >= data.total;

      const tbody = $("audit-rows");
      const items = data.items || [];
      if (!items.length) {
        tbody.innerHTML = `<tr><td colspan="7" class="empty-cell">没有符合筛选条件的审计记录</td></tr>`;
        return;
      }
      tbody.innerHTML = items.map(ev => {
        const resCls = ev.result === "DENIED" || ev.result === "FAILED" ? "danger" : "";
        return `
          <tr>
            <td>#${ev.log_id}</td>
            <td>${escapeHtml(formatTime(ev.occurred_at))}</td>
            <td><strong>${escapeHtml(ev.actor)}</strong></td>
            <td><span class="pill ${ev.action === "ACCESS_DENIED" || ev.action === "LOGIN_FAILED" ? "danger" : "info"}">${escapeHtml(ev.action)}</span></td>
            <td><span class="pill ${resCls}">${escapeHtml(ev.result || "SUCCESS")}</span></td>
            <td>${escapeHtml(ev.subject)}${ev.request_no ? `<small>请求号：${escapeHtml(ev.request_no)}</small>` : ""}</td>
            <td class="code-cell">${escapeHtml(JSON.stringify(ev.detail))}</td>
          </tr>`;
      }).join("");
    } catch (err) {
      toast("加载审计日志失败：" + err.message, true);
    }
  }

  $("audit-search-form").addEventListener("submit", (e) => { e.preventDefault(); loadAuditView(1); });
  $("audit-reset-btn").addEventListener("click", () => { $("audit-search-form").reset(); loadAuditView(1); });
  $("audit-prev").addEventListener("click", () => loadAuditView(opsState.auditPage - 1));
  $("audit-next").addEventListener("click", () => loadAuditView(opsState.auditPage + 1));
  $("audit-refresh-btn").addEventListener("click", () => loadAuditView(opsState.auditPage));
  $("audit-export-btn").addEventListener("click", async () => {
    try {
      const params = buildAuditParams(1);
      params.delete("page");
      params.delete("size");
      await downloadAuthorizedFile("/audit/events/export?" + params.toString(), "MSHD2.0-审计日志.csv");
      toast("审计日志 CSV 已开始下载");
    } catch (err) {
      toast(err.message, true);
    }
  });

  // =========================================================================
  // 4. M12 Backup, Consistency Verification & Controlled Restore (FR-19/20)
  // =========================================================================
  async function loadBackupsView() {
    try {
      const [catalog, restores] = await Promise.all([api("/backups"), api("/restores")]);
      $("bk-dir").textContent = catalog.backup_dir || "./backups";
      $("bk-count").textContent = String((catalog.backups || []).length);
      if (catalog.last_successful_backup) {
        $("bk-last-time").textContent = formatTime(catalog.last_successful_backup.finished_at);
        const rpo = catalog.latest_rpo_seconds ?? 0;
        $("bk-rpo").textContent = rpo < 60 ? `${rpo} 秒` : `${Math.round(rpo / 60)} 分钟`;
      } else {
        $("bk-last-time").textContent = "尚无成功备份";
        $("bk-rpo").textContent = "—";
      }

      const tbody = $("bk-rows");
      const list = catalog.backups || [];
      if (!list.length) {
        tbody.innerHTML = `<tr><td colspan="8" class="empty-cell">尚未创建备份，点击上方「立即创建全量备份」建立可核验快照</td></tr>`;
      } else {
        tbody.innerHTML = list.map(b => `
          <tr>
            <td><strong>#${b.backup_id}</strong><small>${escapeHtml(b.backup_type)}</small></td>
            <td>${escapeHtml(formatTime(b.finished_at || b.started_at))}<small>操作者：${escapeHtml(b.actor)}</small></td>
            <td>记录 ${b.record_count} · 版本 ${b.version_count} · 媒体 ${b.media_count}</td>
            <td>${formatBytes(b.size_bytes)}</td>
            <td class="code-cell">${escapeHtml((b.checksum || "—").slice(0, 16))}${b.checksum ? "…" : ""}</td>
            <td>${statusPill(b.status)}${b.error_msg ? `<small>${escapeHtml(b.error_msg)}</small>` : ""}</td>
            <td>
              <button type="button" class="btn ghost sm" data-bk-verify="${b.backup_id}" ${b.status !== "SUCCESS" ? "disabled" : ""}>一致性核验</button>
              <button type="button" class="btn danger-ghost sm" data-bk-restore="${b.backup_id}" ${b.status !== "SUCCESS" ? "disabled" : ""}>受控恢复</button>
            </td>
          </tr>`).join("");
        tbody.querySelectorAll("button[data-bk-verify]").forEach(btn => {
          btn.addEventListener("click", () => handleVerifyBackup(Number(btn.dataset.bkVerify)));
        });
        tbody.querySelectorAll("button[data-bk-restore]").forEach(btn => {
          btn.addEventListener("click", () => handleRestoreBackup(Number(btn.dataset.bkRestore)));
        });
      }

      const rbody = $("restore-rows");
      if (!restores.length) {
        rbody.innerHTML = `<tr><td colspan="7" class="empty-cell">暂无恢复演练记录</td></tr>`;
      } else {
        rbody.innerHTML = restores.map(r => `
          <tr>
            <td>#${r.restore_id}</td>
            <td>备份 #${r.backup_id}</td>
            <td>${escapeHtml(formatTime(r.recovery_point))}</td>
            <td>RPO ${r.rpo_seconds ?? 0}s / RTO ${r.rto_ms ?? 0}ms</td>
            <td>${statusPill(r.verify_result)}</td>
            <td>${statusPill(r.status)}</td>
            <td>${(r.diff_report || []).length} 项差异</td>
          </tr>`).join("");
      }
    } catch (err) {
      toast("加载备份与恢复信息失败：" + err.message, true);
    }
  }

  function renderVerifyOrRestoreReport(title, ok, summaryText, diffs = []) {
    const box = $("bk-report-box");
    $("bk-report-title").textContent = title;
    $("bk-report-summary").textContent = summaryText;
    $("bk-report-summary").className = "alert" + (ok ? "" : " error");
    const tbody = $("bk-diff-rows");
    if (!diffs.length) {
      tbody.innerHTML = `<tr><td colspan="5" class="empty-cell">0 项差异，数据表、版本链、字典策略与载体 SHA-256 完全一致</td></tr>`;
    } else {
      tbody.innerHTML = diffs.map(d => `
        <tr>
          <td><span class="pill danger">${escapeHtml(d.category)}</span></td>
          <td><code>${escapeHtml(d.item)}</code></td>
          <td class="code-cell">${escapeHtml(d.expected)}</td>
          <td class="code-cell">${escapeHtml(d.actual)}</td>
          <td>${escapeHtml(d.message)}</td>
        </tr>`).join("");
    }
    box.hidden = false;
  }

  async function handleVerifyBackup(id) {
    try {
      const res = await apiJson(`/backups/${id}/verify`, "POST", {});
      renderVerifyOrRestoreReport(
        `备份 #${id} 一致性核验结果（${res.verified ? "通过" : "发现差异"}）`,
        res.verified,
        `预期摘要：${(res.expected_checksum || "—").slice(0, 20)}… ｜ 实测摘要：${(res.actual_checksum || "—").slice(0, 20)}… ｜ 差异数：${res.diff_count}`,
        res.diffs || []
      );
      toast(res.verified ? `备份 #${id} 一致性核验通过` : `备份 #${id} 存在 ${res.diff_count} 项差异`, !res.verified);
    } catch (err) {
      toast("核验失败：" + err.message, true);
    }
  }

  async function handleRestoreBackup(id) {
    if (!window.confirm(`确认从备份 #${id} 执行受控恢复？系统将先校验 SHA-256 与载体清单，若损坏则自动中止并保留原业务状态。`)) {
      return;
    }
    try {
      const res = await apiJson(`/backups/${id}/restore`, "POST", {});
      renderVerifyOrRestoreReport(
        `备份 #${id} 受控恢复完成（恢复任务 #${res.restore_id}）`,
        true,
        `恢复点：${formatTime(res.recovery_point)} ｜ RPO：${res.rpo_seconds} 秒 ｜ RTO：${res.rto_ms} ms ｜ 核验结果：${res.verify_result}`,
        res.diff_report || []
      );
      toast(`备份 #${id} 受控恢复成功`);
      await loadBackupsView();
      if (onAfterRestore) await onAfterRestore();
    } catch (err) {
      if (err.code === "BACKUP_CORRUPTED" && err.data) {
        renderVerifyOrRestoreReport(
          `备份 #${id} 核验失败，已中止恢复并保留恢复前原状态`,
          false,
          `恢复任务 #${err.data.restore_id} 状态：${err.data.status} ｜ 发现 ${(err.data.diff_report || []).length} 项损坏/缺失差异`,
          err.data.diff_report || []
        );
        toast("备份已损坏，已终止恢复并保留原业务状态", true);
        await loadBackupsView();
      } else {
        toast("恢复失败：" + err.message, true);
      }
    }
  }

  $("bk-create-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    const form = e.currentTarget;
    const btn = form.querySelector("button[type=submit]");
    btn.disabled = true;
    setAlert("bk-create-status", "正在导出关系数据、字典策略与多媒体清单并计算 SHA-256…");
    try {
      const note = form.elements.note.value.trim();
      const res = await apiJson("/backups", "POST", { note });
      setAlert("bk-create-status", `备份 #${res.backup_id} 创建成功：记录 ${res.record_count} 条，版本 ${res.version_count} 个，媒体 ${res.media_count} 个，摘要 ${(res.checksum || "").slice(0, 16)}…`);
      form.reset();
      await loadBackupsView();
    } catch (err) {
      setAlert("bk-create-status", err.message, true);
      await loadBackupsView();
    } finally {
      btn.disabled = false;
    }
  });

  $("bk-refresh-btn").addEventListener("click", loadBackupsView);
  $("close-bk-report").addEventListener("click", () => { $("bk-report-box").hidden = true; });

  return {
    openRegionPicker,
    closeRegionPicker,
    loadCodecView,
    populateCodecSelects,
    loadAuditView,
    loadBackupsView,
  };
}
