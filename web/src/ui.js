import { reactive } from "vue";

// 跨页面共享的界面状态：记录详情抽屉、异常队列计数、数据变更通知。
export const ui = reactive({
  drawerOpen: false,
  drawerId: null,
  exceptionCount: 0,
  dataVersion: 0,
});

export function openRecord(id) {
  ui.drawerId = Number(id);
  ui.drawerOpen = true;
}

// 纠错、补正、恢复等写操作完成后调用；各视图 watch(ui.dataVersion) 自行刷新。
export function notifyDataChanged() {
  ui.dataVersion++;
}
