import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

/**
 * 构建产物落在 Spring Boot 的静态资源目录 —— 同源部署，不需要 CORS。
 *
 * <p>构建输出到 generated-app 的 `src/main/resources/static/`，
 * 于是 `mvn package` 打出的 jar 里就带着界面，
 * `java -jar` 起来后直接访问根路径即可 —— 一个可交付的产物，而不是「后端 + 前端两份东西」。
 */
export default defineConfig({
  plugins: [vue()],
  build: {
    outDir: '../generated-app/src/main/resources/static',
    emptyOutDir: true,
    // 单一厂商内网部署，禁用 source map 以减小交付体积（前端资源需 SM3 摘要清单）。
    sourcemap: false,
  },
  server: {
    port: 5173,
    // 开发期把 /api 代理到本地后端，避免跨域配置分叉两套。
    proxy: {
      '/api': {
        target: 'http://localhost:18080',
        changeOrigin: true,
      },
    },
  },
})
