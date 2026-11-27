import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'

/**
 * 前端测试配置。
 *
 * <p>单独于 {@code vite.config.ts}：构建配置关心的是产物落点，
 * 测试配置关心的是运行环境 —— 两者不该互相牵制。
 *
 * <p>{@code environment: 'jsdom'} —— 组件测试需要 DOM。
 * 目前 YAML 编辑工具是纯文本函数，不碰 DOM，但组件测试迟早要碰，
 * 与其到时候再改配置，不如现在就定好。
 */
export default defineConfig({
  plugins: [vue()],
  test: {
    environment: 'jsdom',
    include: ['src/**/*.test.ts', 'src/**/*.spec.ts'],
    // 跑测试时不要顺带构建前端 —— 构建是 build 脚本的事。
    watch: false,
  },
})
