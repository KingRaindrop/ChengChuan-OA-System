import { defineConfig } from 'vite'
export default defineConfig({
  server: {
    host: '127.0.0.1',
    cors: false,
    // Retain the browser's Host/Origin pair so the pilot can enforce same-origin requests.
    proxy: { '/api': {target: 'http://127.0.0.1:8080', changeOrigin: false, xfwd: false} },
  },
  build: {target:'es2022'},
})
