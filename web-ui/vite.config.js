import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import { versionDefine } from './version-plugin.mjs'

export default defineConfig({
  plugins: [react(), versionDefine()],
  server: { host: true, port: 5173 },
})
