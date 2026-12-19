// Offline China 34-province choropleth + verified-coordinate disaster situation map (FR-13 compliant)
import { CHINA_MARITIME_LINES, CHINA_PROVINCES } from "./china-map-data.js?v=3.0.1";
import { escapeHtml, formatTime } from "./api.js?v=3.0.1";
import { hideTooltip, showTooltip } from "./charts.js?v=3.0.1";

const SVG_W = 860;
const SVG_H = 560;
const LON_MIN = 72.5;
const LON_MAX = 136.0;
const LAT_MIN = 17.5;
const LAT_MAX = 54.5;

function project(lon, lat) {
  // Equirectangular projection with cosine(35 deg) aspect correction for China
  const x = ((lon - LON_MIN) / (LON_MAX - LON_MIN)) * (SVG_W - 76) + 28;
  const y = ((LAT_MAX - lat) / (LAT_MAX - LAT_MIN)) * (SVG_H - 52) + 22;
  return [x, y];
}

function ringToPath(ring) {
  if (!ring || !ring.length) return "";
  return ring.map(([lon, lat], i) => {
    const [x, y] = project(lon, lat);
    return (i === 0 ? "M" : "L") + x.toFixed(1) + "," + y.toFixed(1);
  }).join("") + "Z";
}

function lineToPath(pts, ox, oy, sx, sy) {
  return pts.map(([lon, lat], i) => {
    const x = ox + (lon - 106) * sx;
    const y = oy + (25 - lat) * sy;
    return (i === 0 ? "M" : "L") + x.toFixed(1) + "," + y.toFixed(1);
  }).join("");
}

export class SituationMap {
  constructor(hostEl, options = {}) {
    this.host = hostEl;
    this.onPointClick = options.onPointClick || (() => {});
    this.onProvinceClick = options.onProvinceClick || (() => {});
    this.view = { x: 0, y: 0, w: SVG_W, h: SVG_H };
    this.dragging = false;
    this.dragStart = null;
    this.features = [];
    this.provinceStats = new Map();
    this.selectedProvince = "";
    this.svg = null;
    window.addEventListener("mousemove", ev => {
      if (!this.dragging || !this.svg) return;
      const rect = this.svg.getBoundingClientRect();
      const dx = (ev.clientX - this.dragStart.x) * (this.view.w / rect.width);
      const dy = (ev.clientY - this.dragStart.y) * (this.view.h / rect.height);
      this.view = this.clampView({ x: this.dragStart.vx - dx, y: this.dragStart.vy - dy, w: this.view.w, h: this.view.h });
      this.applyViewBox();
    });
    window.addEventListener("mouseup", () => {
      this.dragging = false;
    });
  }

  render(mapPayload, records = []) {
    this.features = mapPayload?.features || [];
    this.provinceStats = new Map();

    // Prefer exact server-side province_summary (avoids 200-record client truncation)
    if (Array.isArray(mapPayload?.province_summary)) {
      for (const p of mapPayload.province_summary) {
        if (!p.code) continue;
        this.provinceStats.set(p.code, {
          total: Number(p.total) || 0,
          valid: Number(p.valid) || 0,
          mapped: Number(p.mapped) || 0,
        });
      }
    } else {
      for (const r of records || []) {
        const code2 = (r.region_code || r.business_code?.slice(0, 2) || "").slice(0, 2);
        if (!code2) continue;
        const cur = this.provinceStats.get(code2) || { total: 0, valid: 0, mapped: 0 };
        cur.total++;
        if (r.quality_status === "有效") cur.valid++;
        if (r.latitude != null && r.longitude != null) cur.mapped++;
        this.provinceStats.set(code2, cur);
      }
    }

    const maxCount = Math.max(...[...this.provinceStats.values()].map(s => s.total), 1);

    const provPaths = CHINA_PROVINCES.map(p => {
      const stat = this.provinceStats.get(p.code);
      const count = stat ? stat.total : 0;
      const fill = this.heatColor(count, maxCount);
      const activeClass = count > 0 ? "prov has-data" : "prov";
      const selClass = this.selectedProvince === p.code ? " selected" : "";
      const d = p.rings.map(ringToPath).join(" ");
      return `<path class="${activeClass}${selClass}" data-code="${p.code}" data-name="${escapeHtml(p.name)}"
        data-total="${count}" data-mapped="${stat ? stat.mapped : 0}"
        d="${d}" fill="${fill}"/>`;
    }).join("");

    // Compact label layer only for provinces with data or major reference hubs
    const labels = CHINA_PROVINCES
      .filter(p => this.provinceStats.has(p.code) || ["11", "31", "44", "51", "63", "65", "54", "23"].includes(p.code))
      .map(p => {
        const [x, y] = project(p.center[0], p.center[1]);
        const has = this.provinceStats.has(p.code);
        const shortName = p.name.replace(/(省|市|壮族自治区|回族自治区|维吾尔自治区|自治区|特别行政区)$/, "");
        const count = has ? ` (${this.provinceStats.get(p.code).total})` : "";
        return `<text x="${x.toFixed(1)}" y="${y.toFixed(1)}" text-anchor="middle" class="map-label ${has ? "active" : ""}">${escapeHtml(shortName + count)}</text>`;
      }).join("");

    // Precise coordinate markers (strictly only records with verified lat/lon & coordinate_source)
    const markers = this.features.map((f, idx) => {
      const [lon, lat] = f.geometry.coordinates;
      const [x, y] = project(lon, lat);
      const props = f.properties || {};
      return `
        <g class="map-pin" data-idx="${idx}" transform="translate(${x.toFixed(1)}, ${y.toFixed(1)})">
          <circle class="pin-pulse" r="11" fill="#d94e2a" fill-opacity="0.22"/>
          <circle class="pin-core" r="5.5" fill="#c0392b" stroke="#ffffff" stroke-width="2"/>
          <text x="9" y="4" class="pin-idx">#${props.record_id}</text>
        </g>`;
    }).join("");

    // South China Sea inset box
    const insetX = SVG_W - 118, insetY = SVG_H - 134;
    const maritimeSvg = CHINA_MARITIME_LINES.map(line =>
      `<path d="${lineToPath(line, insetX + 10, insetY + 14, 5.4, 4.9)}" fill="none" stroke="#5d7f84" stroke-width="1.3" stroke-dasharray="4 2"/>`
    ).join("");

    // Subtle lat/lon graticule
    let grid = "";
    for (let lon = 80; lon <= 130; lon += 10) {
      const [x] = project(lon, LAT_MAX);
      grid += `<line x1="${x.toFixed(1)}" y1="20" x2="${x.toFixed(1)}" y2="${SVG_H - 28}" stroke="#dbe7e8" stroke-width="0.7" stroke-dasharray="3 4"/>`;
      grid += `<text x="${x.toFixed(1)}" y="${SVG_H - 12}" text-anchor="middle" class="grid-txt">${lon}°E</text>`;
    }
    for (let lat = 20; lat <= 50; lat += 10) {
      const [, y] = project(LON_MIN, lat);
      grid += `<line x1="26" y1="${y.toFixed(1)}" x2="${SVG_W - 30}" y2="${y.toFixed(1)}" stroke="#dbe7e8" stroke-width="0.7" stroke-dasharray="3 4"/>`;
      grid += `<text x="22" y="${(y + 3).toFixed(1)}" text-anchor="end" class="grid-txt">${lat}°N</text>`;
    }

    this.host.innerHTML = `
      <svg class="china-svg" viewBox="${this.view.x} ${this.view.y} ${this.view.w} ${this.view.h}" aria-label="中国省级行政区与灾情精确坐标态势地图">
        <rect x="0" y="0" width="${SVG_W}" height="${SVG_H}" fill="#eef5f6"/>
        <g class="map-grid">${grid}</g>
        <g class="map-provinces">${provPaths}</g>
        <g class="map-labels">${labels}</g>
        <g class="map-pins">${markers}</g>
        <g class="map-inset">
          <rect x="${insetX}" y="${insetY}" width="104" height="120" rx="6" fill="#eef5f6" stroke="#9db8bc" stroke-width="1"/>
          ${maritimeSvg}
          <text x="${insetX + 52}" y="${insetY + 112}" text-anchor="middle" class="inset-txt">南海诸岛</text>
        </g>
      </svg>`;

    this.svg = this.host.querySelector("svg");
    this.wireInteractions();
  }

  heatColor(count, maxCount) {
    if (!count) return "#ffffff";
    const ratio = count / maxCount;
    if (ratio >= 0.75) return "#1f7a6e";
    if (ratio >= 0.4) return "#5faea3";
    return "#b4ded7";
  }

  resetView() {
    this.view = { x: 0, y: 0, w: SVG_W, h: SVG_H };
    this.applyViewBox();
  }

  zoom(factor) {
    const nw = Math.max(160, Math.min(SVG_W, this.view.w * factor));
    const nh = (nw / SVG_W) * SVG_H;
    const cx = this.view.x + this.view.w / 2;
    const cy = this.view.y + this.view.h / 2;
    this.view = this.clampView({ x: cx - nw / 2, y: cy - nh / 2, w: nw, h: nh });
    this.applyViewBox();
  }

  focusData() {
    const pts = [];
    for (const f of this.features) {
      pts.push(project(f.geometry.coordinates[0], f.geometry.coordinates[1]));
    }
    if (!pts.length) {
      for (const p of CHINA_PROVINCES) {
        if (this.provinceStats.has(p.code)) {
          for (const ring of p.rings) {
            for (const [lon, lat] of ring) pts.push(project(lon, lat));
          }
        }
      }
    }
    if (!pts.length) {
      this.resetView();
      return;
    }
    const xs = pts.map(p => p[0]);
    const ys = pts.map(p => p[1]);
    const minX = Math.min(...xs), maxX = Math.max(...xs);
    const minY = Math.min(...ys), maxY = Math.max(...ys);
    const pad = 85;
    let w = Math.max(240, (maxX - minX) + pad * 2);
    let h = Math.max(160, (maxY - minY) + pad * 2);
    const aspect = SVG_W / SVG_H;
    if (w / h > aspect) h = w / aspect;
    else w = h * aspect;
    w = Math.min(SVG_W, w);
    h = Math.min(SVG_H, h);
    const cx = (minX + maxX) / 2;
    const cy = (minY + maxY) / 2;
    this.view = this.clampView({ x: cx - w / 2, y: cy - h / 2, w, h });
    this.applyViewBox();
  }

  clampView(v) {
    const x = Math.max(0, Math.min(SVG_W - v.w, v.x));
    const y = Math.max(0, Math.min(SVG_H - v.h, v.y));
    return { x, y, w: v.w, h: v.h };
  }

  applyViewBox() {
    if (this.svg) {
      this.svg.setAttribute("viewBox", `${this.view.x.toFixed(1)} ${this.view.y.toFixed(1)} ${this.view.w.toFixed(1)} ${this.view.h.toFixed(1)}`);
    }
  }

  wireInteractions() {
    if (!this.svg) return;
    this.svg.querySelectorAll(".prov").forEach(el => {
      el.addEventListener("mousemove", ev => {
        const total = Number(el.dataset.total);
        const mapped = Number(el.dataset.mapped);
        const unmapped = total - mapped;
        showTooltip(ev, `<strong>${escapeHtml(el.dataset.name)}</strong>（省码 ${el.dataset.code}）<br>`
          + (total > 0
            ? `行政区匹配：${total} 条（精确坐标 ${mapped} 条 / 缺坐标 ${unmapped} 条）<br><small>点击筛选该省记录</small>`
            : "当前筛选条件下无记录"));
      });
      el.addEventListener("mouseleave", hideTooltip);
      el.addEventListener("click", () => {
        if (Number(el.dataset.total) > 0) {
          this.selectedProvince = el.dataset.code;
          this.onProvinceClick(el.dataset.code, el.dataset.name);
        }
      });
    });

    this.svg.querySelectorAll(".map-pin").forEach(el => {
      const f = this.features[Number(el.dataset.idx)];
      if (!f) return;
      const [lon, lat] = f.geometry.coordinates;
      const p = f.properties || {};
      el.addEventListener("mousemove", ev => {
        ev.stopPropagation();
        showTooltip(ev, `<strong>#${p.record_id} · ${escapeHtml(p.region)}</strong><br>`
          + `经纬度：${lon.toFixed(4)}°E, ${lat.toFixed(4)}°N<br>`
          + `坐标来源：${escapeHtml(p.source)}<br>`
          + `时效时间：${escapeHtml(formatTime(p.updated_at))}<br><small>点击查看记录详情</small>`);
      });
      el.addEventListener("mouseleave", hideTooltip);
      el.addEventListener("click", ev => {
        ev.stopPropagation();
        this.onPointClick(p.record_id);
      });
    });

    this.svg.addEventListener("wheel", ev => {
      ev.preventDefault();
      this.zoom(ev.deltaY > 0 ? 1.2 : 0.82);
    }, { passive: false });

    this.svg.addEventListener("mousedown", ev => {
      this.dragging = true;
      this.dragStart = { x: ev.clientX, y: ev.clientY, vx: this.view.x, vy: this.view.y };
    });
  }
}
