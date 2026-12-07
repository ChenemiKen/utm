import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// `npm run dev` serves on :5173 and proxies the live feed to the dashboard API on :8090.
// `npm run build` writes dist/, which the API serves itself on :8090.
export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      "/ws": { target: "ws://localhost:8090", ws: true },
      "/api": "http://localhost:8090",
    },
  },
});
