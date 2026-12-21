import { createApp } from "vue";
import ElementPlus from "element-plus";
import zhCn from "element-plus/es/locale/lang/zh-cn";
import "element-plus/dist/index.css";
import "@fontsource-variable/newsreader/opsz.css";
import "@fontsource-variable/jetbrains-mono";
import "./styles/main.css";
import App from "./App.vue";
import router from "./router";
import { setUnauthorizedHandler } from "./api";
import { clearSession } from "./session";

setUnauthorizedHandler(() => {
  clearSession();
  router.replace({ name: "login", query: { expired: "1" } });
});

createApp(App).use(ElementPlus, { locale: zhCn }).use(router).mount("#app");
