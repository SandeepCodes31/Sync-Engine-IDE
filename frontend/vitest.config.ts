import { fileURLToPath, URL } from 'node:url'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      'monaco-editor/esm/vs/editor/editor.api.js': fileURLToPath(
        new URL('./src/test/monacoApiShim.ts', import.meta.url),
      ),
    },
  },
  test: {
    environment: 'jsdom',
    globals: true,
    pool: 'vmThreads',
    maxWorkers: 2,
    testTimeout: 25000,
    setupFiles: ['./src/test/setup.ts'],
    server: {
      deps: {
        inline: ['y-monaco'],
      },
    },
  },
})
