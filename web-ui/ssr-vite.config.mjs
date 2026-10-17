import { defineConfig } from 'vite'
export default defineConfig({
  build: {
    ssr: '.ssr-check.jsx',
    outDir: '.ssr-out',
    rollupOptions: { output: { format: 'cjs' } },
  },
  publicDir: false,
})
