import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// In dev, proxy the API to the gateway so the app is same-origin (no CORS, SSE works).
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: { "/api": { target: process.env.GATEWAY_URL ?? "http://localhost:8080", changeOrigin: true } },
  },
});
