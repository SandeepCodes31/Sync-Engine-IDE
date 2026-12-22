/// <reference types="vitest/config" />
import { fileURLToPath, URL } from 'node:url'
import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react(), tailwindcss()],
  resolve: {
    alias: {
      // monaco-editor@0.58 exports double-prefixes ./esm/vs/* when imported by y-monaco
      'monaco-editor/esm/vs/editor/editor.api.js': fileURLToPath(
        new URL(
          './node_modules/monaco-editor/esm/vs/editor/editor.api.js',
          import.meta.url,
        ),
      ),
    },
  },
  test: {
    environment: 'jsdom',
    pool: 'vmThreads',
    testTimeout: 25000,
    maxWorkers: 2,
    setupFiles: ['./src/test/setup.ts'],
    server: {
      deps: {
        inline: ['y-monaco'],
      },
    },
  },
})
