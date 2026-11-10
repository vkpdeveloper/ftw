import { resolve } from 'node:path'
import { defineConfig } from 'electron-vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig({
  main: {},
  // package.json has no "type": "module", so the preload builds as CommonJS,
  // which sandboxed preloads need.
  preload: {},
  renderer: {
    root: resolve(__dirname, 'src/renderer'),
    plugins: [react(), tailwindcss()],
    // Fonts come straight from the phone app's res/font, two levels up.
    server: { fs: { allow: [resolve(__dirname, '../..')] } },
  },
})
