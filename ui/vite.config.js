import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// The build goes straight into Spring Boot's static resources, so the jar serves the UI at "/".
// `npm run dev` proxies API calls to the app on :8080.
const api = ['/accounts', '/transfers', '/reconciliations'];

export default defineConfig({
  plugins: [react()],
  build: {
    outDir: '../target/classes/static',
    emptyOutDir: true,
  },
  server: {
    proxy: Object.fromEntries(api.map((path) => [path, 'http://localhost:8080'])),
  },
});
