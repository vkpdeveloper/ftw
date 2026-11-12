import { resolve } from 'node:path'
import { defineConfig } from 'electron-vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig({
  // The glass addon finds its native file next to itself, so it stays in node_modules.
  main: { build: { externalizeDeps: { include: ['electron-liquid-glass'] } } },
  // package.json has no "type": "module", so the preload builds as CommonJS,
  // which sandboxed preloads need.
  preload: {},
  renderer: {
    root: resolve(__dirname, 'src/renderer'),
    plugins: [react(), tailwindcss()],
    // electron-vite leaves the renderer unminified; minified code parses faster in every window.
    build: { minify: true },
    // Fonts come straight from the phone app's res/font, two levels up.
    server: { fs: { allow: [resolve(__dirname, '../..')] } },
  },
})
