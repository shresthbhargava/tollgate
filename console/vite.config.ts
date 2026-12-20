import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  plugins: [react(), tailwindcss()],
  // The security policy allows no data: fonts, so never turn a small file into one.
  build: { assetsInlineLimit: 0 },
  // "npm run dev" serves the screens and passes API calls to a running gateway.
  server: { proxy: { '/admin': 'http://localhost:8080', '/v1': 'http://localhost:8080', '/demo': 'http://localhost:8080' } },
  test: { include: ['src/**/*.test.{ts,tsx}'] },
});
