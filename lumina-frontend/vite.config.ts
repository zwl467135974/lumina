import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'
import http from 'node:http'

// 部署路径：默认根路径。应用放在企业门户的子路径下时构建前设 VITE_BASE_PATH=/lumina/（两端都要带斜杠）——
// 静态资源与前端路由（router 用的是同一个 base）都落到这个前缀下
const base = process.env.VITE_BASE_PATH || '/'
// 构建目标：默认 'modules'（各浏览器的现代版本，约 Chrome 107+）。内网里的信创浏览器内核较旧时构建前设
// VITE_BUILD_TARGET=chrome86（可逗号分隔多个，如 "chrome86,es2020"）。只降语法，不补 API——
// 内核老到缺 API 的要另加 @vitejs/plugin-legacy
const buildTarget = (process.env.VITE_BUILD_TARGET || '').split(',').map(item => item.trim()).filter(Boolean)

// https://vitejs.dev/config/
export default defineConfig({
  base,
  plugins: [vue()],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src')
    }
  },
  server: {
    port: 3000,
    host: true,
    proxy: {
      // 全部走 Gateway（完整链路验证）
      // Node http-proxy 与 Reactor Netty 默认有 "Data after Connection: close" 兼容问题，
      // 通过强制 keep-alive 请求头 + keep-alive agent 解决
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        agent: new http.Agent({ keepAlive: true, maxSockets: 64 }),
        configure: (proxy) => {
          proxy.on('proxyReq', (proxyReq) => {
            proxyReq.setHeader('Connection', 'keep-alive')
          })
        }
      }
    }
  },
  build: {
    outDir: 'dist',
    sourcemap: false,
    chunkSizeWarningLimit: 1500,
    target: buildTarget.length > 0 ? buildTarget : 'modules',
    rollupOptions: {
      output: {
        manualChunks: {
          'vue-vendor': ['vue', 'vue-router', 'pinia'],
          'element-plus': ['element-plus', '@element-plus/icons-vue']
        }
      }
    }
  }
})
