import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import { versionDefine } from './version-plugin.mjs'

export default defineConfig({
  plugins: [react(), versionDefine()],
  server: {
    host: true,
    port: 5173,
    // v0.9.40：`public/graph.json` 那份副本已经删了（快照只有仓库目录里的那一份）。
    // dev 时把 /graph.json 打到后端——先 `condense serve --port 8080` 再 `npm run dev`，
    // 这样开发时看到的也是真实数据，不用再手工同步副本。
    proxy: { '/graph.json': 'http://127.0.0.1:8080' },
  },
})
