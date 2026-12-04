import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

// The API listens on 8001 (SERVER_PORT). The UI only ever talks to relative URLs.
const api = process.env.VITE_API_TARGET ?? 'http://localhost:8001'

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
      '/incidents': api,
      '/history': api,
    },
  },
})
