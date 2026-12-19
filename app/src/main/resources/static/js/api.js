// Unified API client, session state, and dynamic MSHD 2.0 dictionary catalog

export const ROLE_LABELS = {
  ADMIN: "系统管理员",
  MANAGER: "灾情管理人员",
  ANALYST: "态势分析人员",
  REQUESTER: "外部请求系统",
};

export const SOURCE_LABELS = {
  "100": "前方地震应急指挥部",
  "101": "后方地震应急指挥部",
  "120": "应急指挥技术系统",
  "121": "社会服务工程应急救援系统",
  "140": "危险区预评估工作组",
  "141": "地震应急指挥技术协调组",
  "142": "震后政府信息支持工作项目组",
  "180": "灾情快速上报接收处理系统",
  "181": "地方地震局应急信息服务相关技术系统",
  "199": "其他业务报送",
  "200": "互联网感知",
  "201": "通信网感知",
  "202": "舆情网感知",
  "203": "电力系统感知",
  "204": "交通系统感知",
  "205": "其他泛在感知",
  "300": "其他数据",
};

export const CARRIER_LABELS = {
  "0": "文字",
  "1": "图片",
  "2": "音频",
  "3": "视频",
  "4": "其他",
};

export const MAJOR_LABELS = {
  "1": "震情",
  "2": "人员伤亡及失踪",
  "3": "房屋破坏",
  "4": "生命线工程灾情",
  "5": "次生灾害",
};

export const MAJOR_COLORS = {
  "1": "#2563a6",
  "2": "#c0392b",
  "3": "#d97706",
  "4": "#0d7c6b",
  "5": "#7c3aed",
};

const SUBTYPE_MAP = {
  "101": "震情信息",
  "201": "死亡", "202": "受伤", "203": "失踪",
  "301": "土木", "302": "砖木", "303": "砖混", "304": "框架", "305": "其他",
  "401": "交通", "402": "供水", "403": "输油", "404": "燃气", "405": "电力", "406": "通信", "407": "水利",
  "501": "崩塌", "502": "滑坡", "503": "泥石流", "504": "岩溶塌陷", "505": "地裂缝", "506": "地面沉降", "507": "其他",
};

const INDICATOR_MAP = {
  "1:001": "地理位置", "1:002": "时间", "1:003": "震级", "1:004": "震源深度", "1:005": "烈度",
  "2:001": "受灾人数", "2:002": "受灾程度",
  "3:001": "一般损坏面积", "3:002": "严重损坏面积", "3:003": "受灾程度",
  "4:001": "受灾设施数", "4:002": "受灾范围", "4:003": "受灾程度",
  "5:001": "灾害损失", "5:002": "灾害范围", "5:003": "受灾程度",
};

export const PROVINCE_NAMES = {
  "11": "北京市", "12": "天津市", "13": "河北省", "14": "山西省", "15": "内蒙古自治区",
  "21": "辽宁省", "22": "吉林省", "23": "黑龙江省", "31": "上海市", "32": "江苏省",
  "33": "浙江省", "34": "安徽省", "35": "福建省", "36": "江西省", "37": "山东省",
  "41": "河南省", "42": "湖北省", "43": "湖南省", "44": "广东省", "45": "广西壮族自治区",
  "46": "海南省", "50": "重庆市", "51": "四川省", "52": "贵州省", "53": "云南省",
  "54": "西藏自治区", "61": "陕西省", "62": "甘肃省", "63": "青海省", "64": "宁夏回族自治区",
  "65": "新疆维吾尔自治区", "71": "台湾省", "81": "香港特别行政区", "82": "澳门特别行政区",
};

export const catalogState = {
  version: 1,
  regionCount: 0,
  sources: { ...SOURCE_LABELS },
  carriers: { ...CARRIER_LABELS },
  majors: { ...MAJOR_LABELS },
  subtypes: {},
  indicators: {},
  levels: ["无", "轻微", "中等", "严重", "特别严重"],
  releases: [],
};

export function sourceName(code) {
  return catalogState.sources[code] || SOURCE_LABELS[code] || ("来源 " + code);
}

export function subtypeLabel(typeCode) {
  if (!typeCode || typeCode.length < 3) return typeCode || "—";
  const major = catalogState.majors[typeCode[0]] || MAJOR_LABELS[typeCode[0]] || ("大类" + typeCode[0]);
  const dynamicList = catalogState.subtypes[typeCode[0]] || [];
  const found = dynamicList.find(s => s.code === typeCode);
  const sub = found ? found.name : (SUBTYPE_MAP[typeCode] || typeCode);
  return major + " · " + sub;
}

export function indicatorLabel(typeCode, indCode) {
  if (!typeCode || !indCode) return indCode || "—";
  const dynamicList = catalogState.indicators[typeCode[0]] || [];
  const found = dynamicList.find(i => i.code === indCode);
  if (found) return found.name;
  return INDICATOR_MAP[typeCode[0] + ":" + indCode] || ("指标 " + indCode);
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

export function escapeHtml(str) {
  return String(str ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

export const session = {
  token: "",
  role: "",
  username: "",
  lastResponse: null,
  onUnauthorized: null,
  onTrace: null,
};

export async function api(path, options = {}) {
  const headers = new Headers(options.headers);
  if (session.token && !options.skipAuth && !headers.has("Authorization") && !headers.has("X-MSHD-Key")) {
    headers.set("Authorization", "Bearer " + session.token);
  }
  const method = (options.method || "GET").toUpperCase();
  const response = await fetch("/api/v1" + path, { ...options, headers, cache: "no-store" });
  const rawText = await response.text();
  let parsed = null;
  if (rawText) {
    try {
      parsed = JSON.parse(rawText);
    } catch {
      parsed = null;
    }
  }
  session.lastResponse = {
    at: new Date().toLocaleTimeString("zh-CN", { hour12: false }),
    method,
    path: "/api/v1" + path,
    status: response.status,
    body: parsed ?? rawText,
  };
  if (session.onTrace) session.onTrace(session.lastResponse);

  if (response.status === 401 && path !== "/auth/login" && !options.skipAuth) {
    if (session.onUnauthorized) session.onUnauthorized();
  }
  if (!response.ok) {
    const err = new Error(parsed?.message || ("请求失败（HTTP " + response.status + "）"));
    err.status = response.status;
    err.code = parsed?.code || "";
    err.data = parsed?.data ?? null;
    throw err;
  }
  if (!parsed) {
    throw new Error("服务返回了非 JSON 响应");
  }
  return parsed.data;
}

export function apiJson(path, method, payload, extraOptions = {}) {
  const headers = new Headers(extraOptions.headers);
  headers.set("Content-Type", "application/json");
  return api(path, {
    ...extraOptions,
    method,
    headers,
    body: JSON.stringify(payload),
  });
}

export async function loadDictionaryCatalog() {
  const data = await api("/dictionaries/current");
  catalogState.version = data.version || 1;
  catalogState.regionCount = data.region_count || 0;
  catalogState.sources = { ...SOURCE_LABELS, ...(data.sources || {}) };
  catalogState.carriers = { ...CARRIER_LABELS, ...(data.carriers || {}) };
  catalogState.majors = { ...MAJOR_LABELS, ...(data.majors || {}) };
  catalogState.subtypes = data.subtypes || {};
  catalogState.indicators = data.indicators || {};
  catalogState.levels = data.levels || catalogState.levels;
  catalogState.releases = data.releases || [];
  return catalogState;
}

export async function fetchMediaBlob(recordId, versionNo) {
  const response = await fetch(
    `/api/v1/records/${encodeURIComponent(recordId)}/versions/${encodeURIComponent(versionNo)}/media`,
    { headers: { Authorization: "Bearer " + session.token }, cache: "no-store" }
  );
  if (!response.ok) {
    let errMsg = `无法读取该版本媒体（HTTP ${response.status}）`;
    try {
      const err = await response.json();
      if (err?.message) errMsg = err.message;
    } catch {}
    throw new Error(errMsg);
  }
  return await response.blob();
}

export async function fetchMediaRefBlob(mediaRef) {
  const response = await fetch(mediaRef, {
    headers: { Authorization: "Bearer " + session.token },
    cache: "no-store",
  });
  if (!response.ok) {
    let errMsg = `无法读取授权载体（HTTP ${response.status}）`;
    try {
      const err = await response.json();
      if (err?.message) errMsg = err.message;
    } catch {}
    throw new Error(errMsg);
  }
  return await response.blob();
}

export async function downloadAuthorizedFile(path, filename) {
  const response = await fetch("/api/v1" + path, {
    headers: { Authorization: "Bearer " + session.token },
    cache: "no-store",
  });
  if (!response.ok) {
    let errMsg = `导出失败（HTTP ${response.status}）`;
    try {
      const err = await response.json();
      if (err?.message) errMsg = err.message;
    } catch {}
    throw new Error(errMsg);
  }
  const blob = await response.blob();
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1500);
}
