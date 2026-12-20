import { reactive } from "vue";

const KEY = "mshd.session";
const EMPTY = { token: "", role: "", username: "" };

function load() {
  try {
    return { ...EMPTY, ...JSON.parse(sessionStorage.getItem(KEY) || "{}") };
  } catch {
    return { ...EMPTY };
  }
}

// 只存 sessionStorage：关闭标签页即失效，刷新页面保留登录。
export const session = reactive(load());

export function setSession(next) {
  Object.assign(session, EMPTY, next);
  try { sessionStorage.setItem(KEY, JSON.stringify(session)); } catch { /* 隐私模式下忽略 */ }
}

export function clearSession() {
  Object.assign(session, EMPTY);
  try { sessionStorage.removeItem(KEY); } catch { /* 忽略 */ }
}

export function hasRole(...roles) {
  return roles.flat().includes(session.role);
}

export const ROLE_LABELS = {
  ADMIN: "系统管理员",
  MANAGER: "灾情管理人员",
  ANALYST: "态势分析人员",
  REQUESTER: "外部请求系统",
};
