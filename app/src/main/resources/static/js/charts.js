// Offline high-DPI SVG visualization components for MSHD 2.0 (zero external CDN dependencies)
import { MAJOR_COLORS, MAJOR_LABELS, PROVINCE_NAMES, escapeHtml, indicatorLabel, sourceName, subtypeLabel } from "./api.js?v=3.0.0";

const PALETTE = ["#0d6e61", "#2563a6", "#d97706", "#7c3aed", "#c0392b", "#0891b2", "#4d7c0f", "#be185d"];

let tooltipEl = null;
function getTooltip() {
  if (!tooltipEl) {
    tooltipEl = document.createElement("div");
    tooltipEl.className = "viz-tooltip";
    tooltipEl.hidden = true;
    document.body.append(tooltipEl);
  }
  return tooltipEl;
}

export function showTooltip(event, html) {
  const tip = getTooltip();
  tip.innerHTML = html;
  tip.hidden = false;
  const pad = 14;
  const x = Math.min(window.innerWidth - tip.offsetWidth - pad, event.clientX + pad);
  const y = Math.min(window.innerHeight - tip.offsetHeight - pad, event.clientY + pad);
  tip.style.left = Math.max(8, x) + "px";
  tip.style.top = Math.max(8, y) + "px";
}

export function hideTooltip() {
  if (tooltipEl) tooltipEl.hidden = true;
}

function emptyBox(container, text) {
  container.innerHTML = `<div class="chart-empty">${escapeHtml(text)}</div>`;
}

/**
 * 1. Disaster Major-Category Donut Chart (supports both server summary array & raw record array)
 */
export function renderCategoryDonut(container, recordsOrSummary) {
  let entries = [];
  let total = 0;
  if (Array.isArray(recordsOrSummary) && recordsOrSummary.length && recordsOrSummary[0].major_code != null) {
    entries = recordsOrSummary.map(item => [item.major_code, Number(item.count) || 0, item.major_name]);
    total = entries.reduce((acc, [, c]) => acc + c, 0);
  } else {
    const valid = (recordsOrSummary || []).filter(r => r.quality_status === "有效");
    const counts = new Map();
    for (const r of valid) {
      const m = (r.disaster_type_code || r.business_code?.slice(30, 31) || "?")[0];
      counts.set(m, (counts.get(m) || 0) + 1);
    }
    entries = [...counts.entries()].sort((a, b) => b[1] - a[1]).map(([m, c]) => [m, c, MAJOR_LABELS[m] || ("类别 " + m)]);
    total = valid.length;
  }
  if (!total) {
    emptyBox(container, "当前范围暂无有效灾情记录");
    return;
  }
  const cx = 104, cy = 104, r = 74, stroke = 24;
  const circ = 2 * Math.PI * r;
  let offset = 0;

  const segments = entries.map(([major, count, customLabel], i) => {
    const frac = count / total;
    const len = frac * circ;
    const color = MAJOR_COLORS[major] || PALETTE[i % PALETTE.length];
    const label = customLabel || MAJOR_LABELS[major] || ("类别 " + major);
    const seg = `<circle class="donut-seg" cx="${cx}" cy="${cy}" r="${r}" fill="none"
      stroke="${color}" stroke-width="${stroke}"
      stroke-dasharray="${len.toFixed(2)} ${(circ - len).toFixed(2)}"
      stroke-dashoffset="${(-offset).toFixed(2)}"
      data-label="${escapeHtml(label)}" data-count="${count}" data-pct="${(frac * 100).toFixed(1)}"/>`;
    offset += len;
    return { seg, major, label, count, pct: (frac * 100).toFixed(1), color };
  });

  container.innerHTML = `
    <div class="donut-layout">
      <svg class="donut-svg" viewBox="0 0 208 208" aria-label="灾情大类分布环形图">
        <circle cx="${cx}" cy="${cy}" r="${r}" fill="none" stroke="#e8eff0" stroke-width="${stroke}"/>
        <g transform="rotate(-90 ${cx} ${cy})">${segments.map(s => s.seg).join("")}</g>
        <text x="${cx}" y="${cy - 4}" text-anchor="middle" class="donut-total">${total}</text>
        <text x="${cx}" y="${cy + 16}" text-anchor="middle" class="donut-sub">有效灾情</text>
      </svg>
      <ul class="chart-legend">
        ${segments.map(s => `
          <li>
            <span class="legend-dot" style="background:${s.color}"></span>
            <span class="legend-name">${escapeHtml(s.label)}</span>
            <strong class="legend-val">${s.count}</strong>
            <span class="legend-pct">${s.pct}%</span>
          </li>`).join("")}
      </ul>
    </div>`;

  container.querySelectorAll(".donut-seg").forEach(el => {
    el.addEventListener("mousemove", ev => {
      showTooltip(ev, `<strong>${el.dataset.label}</strong><br>有效记录：${el.dataset.count} 条（${el.dataset.pct}%）`);
    });
    el.addEventListener("mouseleave", hideTooltip);
  });
}

/**
 * 2. Horizontal Ranked Bars (Data Sources or Provinces)
 */
export function renderRankedBars(container, items, emptyText = "暂无分布数据") {
  if (!items.length) {
    emptyBox(container, emptyText);
    return;
  }
  const max = Math.max(...items.map(i => i.count), 1);
  const total = items.reduce((acc, i) => acc + i.count, 0) || 1;
  container.innerHTML = `<div class="rank-bars">${items.slice(0, 8).map((item, idx) => {
    const pct = Math.max(4, Math.round((item.count / max) * 100));
    const share = ((item.count / total) * 100).toFixed(1);
    const color = item.color || PALETTE[idx % PALETTE.length];
    return `
      <div class="rank-row" data-tip="${escapeHtml(item.label)}：${item.count} 条（占 ${share}%）">
        <div class="rank-meta">
          <span class="rank-label" title="${escapeHtml(item.label)}">${escapeHtml(item.label)}</span>
          <span class="rank-num"><strong>${item.count}</strong> <small>${share}%</small></span>
        </div>
        <div class="rank-track"><div class="rank-fill" style="width:${pct}%;background:${color}"></div></div>
      </div>`;
  }).join("")}</div>`;

  container.querySelectorAll(".rank-row").forEach(el => {
    el.addEventListener("mousemove", ev => showTooltip(ev, el.dataset.tip));
    el.addEventListener("mouseleave", hideTooltip);
  });
}

/**
 * 3. Recent Effective-Time Activity Bar/Line Chart (supports server summary array & raw records)
 */
export function renderTimelineChart(container, recordsOrSummary) {
  if (!recordsOrSummary || !recordsOrSummary.length) {
    emptyBox(container, "暂无时效时间分布数据");
    return;
  }
  let days;
  if (recordsOrSummary[0].day != null) {
    days = recordsOrSummary.map(item => [item.day, { valid: item.valid_count || 0, review: item.review_count || 0 }]).slice(-12);
  } else {
    const byDay = new Map();
    for (const r of recordsOrSummary) {
      const day = (r.effective_at || r.quake_time || "").slice(0, 10);
      if (!day) continue;
      const cur = byDay.get(day) || { valid: 0, review: 0 };
      if (r.quality_status === "有效") cur.valid++;
      else cur.review++;
      byDay.set(day, cur);
    }
    days = [...byDay.entries()].sort((a, b) => a[0].localeCompare(b[0])).slice(-12);
  }
  if (!days.length) {
    emptyBox(container, "暂无有效日期记录");
    return;
  }
  const W = 520, H = 200, padL = 36, padR = 16, padT = 18, padB = 38;
  const plotW = W - padL - padR;
  const plotH = H - padT - padB;
  const maxVal = Math.max(...days.map(([, v]) => v.valid + v.review), 2);
  const step = plotW / days.length;
  const barW = Math.min(34, Math.max(12, step * 0.52));

  const gridLines = [0, 0.5, 1].map(f => {
    const y = padT + plotH * (1 - f);
    const val = Math.round(maxVal * f);
    return `<line x1="${padL}" y1="${y}" x2="${W - padR}" y2="${y}" stroke="#e3ecec" stroke-dasharray="3 3"/>
            <text x="${padL - 8}" y="${y + 4}" text-anchor="end" class="axis-txt">${val}</text>`;
  }).join("");

  const bars = days.map(([day, v], idx) => {
    const x = padL + idx * step + (step - barW) / 2;
    const hValid = (v.valid / maxVal) * plotH;
    const hRev = (v.review / maxVal) * plotH;
    const yValid = padT + plotH - hValid;
    const yRev = yValid - hRev;
    const shortDay = day.slice(5);
    return `
      <g class="tbar" data-day="${day}" data-valid="${v.valid}" data-review="${v.review}">
        ${v.valid > 0 ? `<rect x="${x.toFixed(1)}" y="${yValid.toFixed(1)}" width="${barW.toFixed(1)}" height="${hValid.toFixed(1)}" rx="3" fill="#0d6e61"/>` : ""}
        ${v.review > 0 ? `<rect x="${x.toFixed(1)}" y="${yRev.toFixed(1)}" width="${barW.toFixed(1)}" height="${hRev.toFixed(1)}" rx="3" fill="#d97706"/>` : ""}
        <text x="${(x + barW / 2).toFixed(1)}" y="${H - 14}" text-anchor="middle" class="axis-txt">${shortDay}</text>
      </g>`;
  }).join("");

  container.innerHTML = `
    <svg class="chart-svg" viewBox="0 0 ${W} ${H}" aria-label="时效入库趋势图">
      ${gridLines}
      <line x1="${padL}" y1="${padT + plotH}" x2="${W - padR}" y2="${padT + plotH}" stroke="#b8cbcb"/>
      ${bars}
    </svg>
    <div class="inline-legend">
      <span><i style="background:#0d6e61"></i>有效记录</span>
      <span><i style="background:#d97706"></i>待校核记录</span>
    </div>`;

  container.querySelectorAll(".tbar").forEach(el => {
    el.addEventListener("mousemove", ev => {
      showTooltip(ev, `<strong>${el.dataset.day}</strong><br>有效：${el.dataset.valid} 条<br>待校核：${el.dataset.review} 条`);
    });
    el.addEventListener("mouseleave", hideTooltip);
  });
}

/**
 * 4. Grouped Source-Split Bar Chart for Statistics View (honors SUM vs MAX_AVG)
 */
export function renderGroupedStatChart(container, rows, groupBy) {
  if (!rows.length) {
    emptyBox(container, "当前筛选与指标下无有效统计项");
    return;
  }
  const groups = [...new Set(rows.map(r => r.group))];
  const sources = [...new Set(rows.map(r => r.source))];
  const unit = rows[0].unit || "";
  const isMaxAvg = rows[0].aggregation === "MAX_AVG";

  const W = 620, H = 260, padL = 58, padR = 20, padT = 24, padB = 46;
  const plotW = W - padL - padR;
  const plotH = H - padT - padB;
  const maxVal = Math.max(...rows.map(r => Number(r.max_value ?? r.value) || 0), 1);
  const niceMax = niceCeiling(maxVal);

  const gStep = plotW / Math.max(groups.length, 1);
  const slotW = Math.min(130, gStep * 0.72);
  const barW = Math.min(38, Math.max(14, (slotW / Math.max(sources.length, 1)) - 4));

  const grid = [0, 0.25, 0.5, 0.75, 1].map(f => {
    const y = padT + plotH * (1 - f);
    const val = formatAxisNum(niceMax * f);
    return `<line x1="${padL}" y1="${y}" x2="${W - padR}" y2="${y}" stroke="#e3ecec" stroke-dasharray="3 3"/>
            <text x="${padL - 8}" y="${y + 4}" text-anchor="end" class="axis-txt">${val}</text>`;
  }).join("");

  const map = new Map();
  for (const r of rows) {
    map.set(r.group + "|" + r.source, r);
  }

  let barsSvg = "";
  groups.forEach((g, gi) => {
    const gCenter = padL + gi * gStep + gStep / 2;
    const totalW = sources.length * (barW + 4) - 4;
    const startX = gCenter - totalW / 2;
    const gLabel = formatGroupLabel(groupBy, g);

    sources.forEach((src, si) => {
      const item = map.get(g + "|" + src);
      if (!item) return;
      const val = Number(item.value) || 0;
      const h = (val / niceMax) * plotH;
      const x = startX + si * (barW + 4);
      const y = padT + plotH - h;
      const color = PALETTE[si % PALETTE.length];
      let extra = "";
      if (isMaxAvg && item.min_value != null && item.avg_value != null) {
        const yMin = padT + plotH - (Number(item.min_value) / niceMax) * plotH;
        const yAvg = padT + plotH - (Number(item.avg_value) / niceMax) * plotH;
        extra = `
          <line x1="${(x + barW / 2).toFixed(1)}" y1="${y.toFixed(1)}" x2="${(x + barW / 2).toFixed(1)}" y2="${yMin.toFixed(1)}" stroke="#102a2e" stroke-width="2"/>
          <circle cx="${(x + barW / 2).toFixed(1)}" cy="${yAvg.toFixed(1)}" r="4" fill="#ffffff" stroke="#102a2e" stroke-width="2"/>`;
      }
      const tipText = isMaxAvg
        ? `<strong>${escapeHtml(gLabel)} · ${escapeHtml(sourceName(src))}</strong><br>口径：极值/均值（不累加）<br>最大：${item.max_value} ${escapeHtml(unit)} · 最小：${item.min_value} ${escapeHtml(unit)}<br>均值：${item.avg_value} ${escapeHtml(unit)}（样本 ${item.record_count} 条）`
        : `<strong>${escapeHtml(gLabel)} · ${escapeHtml(sourceName(src))}</strong><br>口径：按来源求和（SUM）<br>合计：${item.value} ${escapeHtml(unit)}（样本 ${item.record_count} 条）`;
      barsSvg += `
        <g class="sbar" data-tip="${escapeHtml(tipText)}">
          <rect x="${x.toFixed(1)}" y="${y.toFixed(1)}" width="${barW.toFixed(1)}" height="${Math.max(2, h).toFixed(1)}" rx="4" fill="${color}" fill-opacity="${isMaxAvg ? "0.82" : "0.94"}"/>
          ${extra}
          <text x="${(x + barW / 2).toFixed(1)}" y="${Math.max(12, y - 6).toFixed(1)}" text-anchor="middle" class="bar-val">${item.value}</text>
        </g>`;
    });

    const shortG = gLabel.length > 10 ? gLabel.slice(0, 9) + "…" : gLabel;
    barsSvg += `<text x="${gCenter.toFixed(1)}" y="${H - 16}" text-anchor="middle" class="axis-txt" title="${escapeHtml(gLabel)}">${escapeHtml(shortG)}</text>`;
  });

  container.innerHTML = `
    <div class="chart-unit-bar">
      <span>单位：<strong>${escapeHtml(unit || "—")}</strong></span>
      <span>聚合方式：<strong>${isMaxAvg ? "极值/均值（圆点为均值，柱顶为最大值）" : "同来源兼容单位求和"}</strong></span>
    </div>
    <svg class="chart-svg" viewBox="0 0 ${W} ${H}" aria-label="按来源分列统计柱状图">
      ${grid}
      <line x1="${padL}" y1="${padT + plotH}" x2="${W - padR}" y2="${padT + plotH}" stroke="#9db6b6"/>
      ${barsSvg}
    </svg>
    <div class="inline-legend">
      ${sources.map((src, i) => `<span><i style="background:${PALETTE[i % PALETTE.length]}"></i>${escapeHtml(sourceName(src))} (${src})</span>`).join("")}
    </div>`;

  container.querySelectorAll(".sbar").forEach(el => {
    el.addEventListener("mousemove", ev => showTooltip(ev, el.dataset.tip));
    el.addEventListener("mouseleave", hideTooltip);
  });
}

export function formatGroupLabel(groupBy, group) {
  if (groupBy === "source") return sourceName(group);
  if (groupBy === "province") return PROVINCE_NAMES[group] || ("省码 " + group);
  if (groupBy === "disaster_type") return subtypeLabel(group);
  if (groupBy === "event" && group.length === 26) {
    return (PROVINCE_NAMES[group.slice(0, 2)] || group.slice(0, 6)) + " " + group.slice(12, 20);
  }
  return group;
}

export function metricKeyOf(row) {
  return `${row.disaster_type}|${row.indicator}|${row.unit}`;
}

export function metricTitleOf(row) {
  return `${subtypeLabel(row.disaster_type)} · ${indicatorLabel(row.disaster_type, row.indicator)}（${row.unit}）`;
}

function niceCeiling(v) {
  if (v <= 0) return 10;
  const pow = Math.pow(10, Math.floor(Math.log10(v)));
  const norm = v / pow;
  const nice = norm <= 1.2 ? 1.2 : norm <= 2 ? 2 : norm <= 5 ? 5 : 10;
  return nice * pow;
}

function formatAxisNum(n) {
  if (n >= 10000) return (n / 10000).toFixed(n % 10000 === 0 ? 0 : 1) + "万";
  return Number.isInteger(n) ? String(n) : n.toFixed(1);
}
