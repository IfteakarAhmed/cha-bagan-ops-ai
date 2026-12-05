import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

// Default API target is http://localhost:8080 (override with VITE_API_BASE or VITE_API_TARGET).
const api = process.env.VITE_API_TARGET || process.env.VITE_API_BASE || 'http://localhost:8080'

export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    port: 5173,
    proxy: {
      '/healthz': api,
      '/readyz': api,
      '/services': api,
      '/slo': api,
      '/scenarios': api,
      '/observations': api,
      '/incidents': api,
      '/history': api,
      '/agent': api,
    },
  },
})
