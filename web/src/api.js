import { reactive, shallowRef } from "vue";
import { session } from "./session";

let onUnauthorized = () => {};
export function setUnauthorizedHandler(fn) {
  onUnauthorized = fn;
}

// 最近一次接口往返，供"接口日志"查看。
export const lastResponse = shallowRef(null);

async function readError(response, fallback) {
  try {
    const body = await response.json();
    if (body?.message) return body.message;
  } catch { /* 非 JSON 响应 */ }
  return fallback;
}

function authHeaders(extra) {
  const headers = new Headers(extra);
  if (session.token && !headers.has("Authorization") && !headers.has("X-MSHD-Key")) {
    headers.set("Authorization", "Bearer " + session.token);
  }
  return headers;
}

export async function api(path, options = {}) {
  const headers = options.skipAuth ? new Headers(options.headers) : authHeaders(options.headers);
  const method = (options.method || "GET").toUpperCase();
  const response = await fetch("/api/v1" + path, { ...options, headers, cache: "no-store" });
  const rawText = await response.text();
  let parsed = null;
  if (rawText) {
    try { parsed = JSON.parse(rawText); } catch { parsed = null; }
  }
  lastResponse.value = {
    at: new Date().toLocaleTimeString("zh-CN", { hour12: false }),
    method,
    path: "/api/v1" + path,
    status: response.status,
    body: parsed ?? rawText,
  };
  if (response.status === 401 && path !== "/auth/login" && !options.skipAuth) {
    onUnauthorized();
  }
  if (!response.ok) {
    const err = new Error(parsed?.message || `请求失败（HTTP ${response.status}）`);
    err.status = response.status;
    err.code = parsed?.code || "";
    err.data = parsed?.data ?? null;
    throw err;
  }
  if (!parsed) throw new Error("服务返回了非 JSON 响应");
  return parsed.data;
}

export function apiJson(path, method, payload, options = {}) {
  const headers = new Headers(options.headers);
  headers.set("Content-Type", "application/json");
  return api(path, { ...options, method, headers, body: JSON.stringify(payload ?? {}) });
}

export function apiForm(path, formData, options = {}) {
  return api(path, { ...options, method: "POST", body: formData });
}

export function query(params) {
  const search = new URLSearchParams();
  for (const [k, v] of Object.entries(params || {})) {
    if (v === undefined || v === null) continue;
    const text = String(v).trim();
    if (text) search.set(k, text);
  }
  const s = search.toString();
  return s ? "?" + s : "";
}

// 带鉴权读取二进制内容；url 为完整路径（如输出快照里的 media_ref）。
export async function fetchBlob(url) {
  const response = await fetch(url, { headers: authHeaders(), cache: "no-store" });
  if (!response.ok) throw new Error(await readError(response, `读取失败（HTTP ${response.status}）`));
  return response.blob();
}

export function fetchMediaBlob(recordId, versionNo) {
  return fetchBlob(`/api/v1/records/${encodeURIComponent(recordId)}/versions/${encodeURIComponent(versionNo)}/media`);
}

function saveBlob(blob, filename) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1500);
}

export async function downloadFile(path, filename) {
  saveBlob(await fetchBlob("/api/v1" + path), filename);
}

export function downloadText(text, filename, type = "text/csv;charset=utf-8") {
  saveBlob(new Blob([text], { type }), filename);
}

export function toCsv(rows) {
  return "﻿" + rows.map(r => r.map(v => `"${String(v ?? "").replaceAll('"', '""')}"`).join(",")).join("\r\n");
}

export function newBatchId(prefix = "WEB") {
  return prefix + "-" + crypto.randomUUID().slice(0, 18).toUpperCase();
}

export function formatTime(iso) {
  if (!iso || typeof iso !== "string") return "—";
  return iso.slice(0, 19).replace("T", " ");
}

export function formatBytes(bytes) {
  const n = Number(bytes) || 0;
  if (n < 1024) return n + " B";
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + " KB";
  return (n / (1024 * 1024)).toFixed(2) + " MB";
}

// ---------------------------------------------------------------------------
// 编码字典（服务端 /dictionaries/current 下发，本地常量兜底）
// ---------------------------------------------------------------------------
export const SOURCE_LABELS = {
  "100": "前方地震应急指挥部", "101": "后方地震应急指挥部", "120": "应急指挥技术系统",
  "121": "社会服务工程应急救援系统", "140": "危险区预评估工作组", "141": "地震应急指挥技术协调组",
  "142": "震后政府信息支持工作项目组", "180": "灾情快速上报接收处理系统",
  "181": "地方地震局应急信息服务相关技术系统", "199": "其他业务报送", "200": "互联网感知",
  "201": "通信网感知", "202": "舆情网感知", "203": "电力系统感知", "204": "交通系统感知",
  "205": "其他泛在感知", "300": "其他数据",
};

export const CARRIER_LABELS = { "0": "文字", "1": "图片", "2": "音频", "3": "视频", "4": "其他" };

export const MAJOR_LABELS = {
  "1": "震情", "2": "人员伤亡及失踪", "3": "房屋破坏", "4": "生命线工程灾情", "5": "次生灾害",
};

export const LEVELS = ["无", "轻微", "中等", "严重", "特别严重"];

export const PROVINCE_NAMES = {
  "11": "北京市", "12": "天津市", "13": "河北省", "14": "山西省", "15": "内蒙古自治区",
  "21": "辽宁省", "22": "吉林省", "23": "黑龙江省", "31": "上海市", "32": "江苏省",
  "33": "浙江省", "34": "安徽省", "35": "福建省", "36": "江西省", "37": "山东省",
  "41": "河南省", "42": "湖北省", "43": "湖南省", "44": "广东省", "45": "广西壮族自治区",
  "46": "海南省", "50": "重庆市", "51": "四川省", "52": "贵州省", "53": "云南省",
  "54": "西藏自治区", "61": "陕西省", "62": "甘肃省", "63": "青海省", "64": "宁夏回族自治区",
  "65": "新疆维吾尔自治区", "71": "台湾省", "81": "香港特别行政区", "82": "澳门特别行政区",
};

const SUBTYPE_FALLBACK = {
  "101": "震情信息",
  "201": "死亡", "202": "受伤", "203": "失踪",
  "301": "土木", "302": "砖木", "303": "砖混", "304": "框架", "305": "其他",
  "401": "交通", "402": "供水", "403": "输油", "404": "燃气", "405": "电力", "406": "通信", "407": "水利",
  "501": "崩塌", "502": "滑坡", "503": "泥石流", "504": "岩溶塌陷", "505": "地裂缝", "506": "地面沉降", "507": "其他",
};

const INDICATOR_FALLBACK = {
  "1:001": "地理位置", "1:002": "时间", "1:003": "震级", "1:004": "震源深度", "1:005": "烈度",
  "2:001": "受灾人数", "2:002": "受灾程度",
  "3:001": "一般损坏面积", "3:002": "严重损坏面积", "3:003": "受灾程度",
  "4:001": "受灾设施数", "4:002": "受灾范围", "4:003": "受灾程度",
  "5:001": "灾害损失", "5:002": "灾害范围", "5:003": "受灾程度",
};

export const catalog = reactive({
  version: 1,
  regionCount: 0,
  sources: { ...SOURCE_LABELS },
  carriers: { ...CARRIER_LABELS },
  majors: { ...MAJOR_LABELS },
  subtypes: {},
  indicators: {},
  levels: [...LEVELS],
  releases: [],
});

export async function loadCatalog() {
  const data = await api("/dictionaries/current");
  Object.assign(catalog, {
    version: data.version || 1,
    regionCount: data.region_count || 0,
    sources: { ...SOURCE_LABELS, ...(data.sources || {}) },
    carriers: { ...CARRIER_LABELS, ...(data.carriers || {}) },
    majors: { ...MAJOR_LABELS, ...(data.majors || {}) },
    subtypes: data.subtypes || {},
    indicators: data.indicators || {},
    levels: data.levels || [...LEVELS],
    releases: data.releases || [],
  });
  return catalog;
}

export function sourceName(code) {
  return catalog.sources[code] || SOURCE_LABELS[code] || "来源 " + code;
}

export function majorName(code) {
  return catalog.majors[code] || MAJOR_LABELS[code] || "大类 " + code;
}

export function subtypeName(typeCode) {
  if (!typeCode || typeCode.length < 3) return typeCode || "—";
  const found = (catalog.subtypes[typeCode[0]] || []).find(s => s.code === typeCode);
  return found ? found.name : SUBTYPE_FALLBACK[typeCode] || typeCode;
}

export function subtypeLabel(typeCode) {
  if (!typeCode || typeCode.length < 3) return typeCode || "—";
  return majorName(typeCode[0]) + " · " + subtypeName(typeCode);
}

export function indicatorLabel(typeCode, indCode) {
  if (!typeCode || !indCode) return indCode || "—";
  const found = (catalog.indicators[typeCode[0]] || []).find(i => i.code === indCode);
  if (found) return found.name;
  return INDICATOR_FALLBACK[typeCode[0] + ":" + indCode] || "指标 " + indCode;
}

export function provinceName(code2) {
  return PROVINCE_NAMES[code2] || "省码 " + code2;
}

// 行政区全称只保留最后两级，便于在表格和列表里一行显示。
export function shortRegion(name) {
  const parts = String(name || "").split(/\s+/).filter(Boolean);
  return parts.length > 2 ? parts.slice(-2).join(" ") : parts.join(" ");
}

export function valueText(record) {
  const text = [record.indicator_value, record.unit].filter(Boolean).join(" ");
  if (text) return text;
  return record.media_name ? "媒体附件" : "—";
}
