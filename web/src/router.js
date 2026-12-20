import { createRouter, createWebHashHistory } from "vue-router";
import { hasRole, session } from "./session";

const READERS = ["ADMIN", "MANAGER", "ANALYST"];
const EDITORS = ["ADMIN", "MANAGER"];

// group 只用于侧栏分段，不显示标题。
export const appRoutes = [
  { path: "/overview", name: "overview", component: () => import("./views/OverviewView.vue"), meta: { title: "态势总览", roles: READERS, group: 1 } },
  { path: "/records", name: "records", component: () => import("./views/RecordsView.vue"), meta: { title: "灾情列表", roles: READERS, group: 2 } },
  { path: "/ingest", name: "ingest", component: () => import("./views/IngestView.vue"), meta: { title: "接入与校核", roles: EDITORS, group: 2 } },
  { path: "/codec", name: "codec", component: () => import("./views/CodecView.vue"), meta: { title: "编码助手", roles: READERS, group: 2 } },
  { path: "/stats", name: "stats", component: () => import("./views/StatsView.vue"), meta: { title: "统计分析", roles: READERS, group: 3 } },
  { path: "/map", name: "map", component: () => import("./views/MapView.vue"), meta: { title: "态势地图", roles: READERS, group: 3 } },
  { path: "/outputs", name: "outputs", component: () => import("./views/OutputsView.vue"), meta: { title: "数据输出", roles: ["ADMIN", "REQUESTER"], group: 4 } },
  { path: "/accounts", name: "accounts", component: () => import("./views/AccountsView.vue"), meta: { title: "账户与角色", roles: ["ADMIN"], group: 5 } },
  { path: "/system", name: "system", component: () => import("./views/SystemView.vue"), meta: { title: "字典与时效", roles: ["ADMIN"], group: 5 } },
  { path: "/audit", name: "audit", component: () => import("./views/AuditView.vue"), meta: { title: "审计日志", roles: ["ADMIN"], group: 5 } },
  { path: "/backups", name: "backups", component: () => import("./views/BackupsView.vue"), meta: { title: "备份与恢复", roles: ["ADMIN"], group: 5 } },
];

export function homeRoute() {
  return appRoutes.find(r => hasRole(r.meta.roles))?.name || "login";
}

const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: "/login", name: "login", component: () => import("./views/LoginView.vue"), meta: { public: true } },
    { path: "/", component: () => import("./components/AppShell.vue"), children: appRoutes },
    { path: "/:pathMatch(.*)*", redirect: "/" },
  ],
});

router.beforeEach(to => {
  if (to.meta.public) return session.token ? { name: homeRoute() } : true;
  if (!session.token) return { name: "login" };
  if (!to.name || (to.meta.roles && !hasRole(to.meta.roles))) return { name: homeRoute() };
  return true;
});

export default router;
