import { defineConfig, loadEnv } from "vite";
import react from "@vitejs/plugin-react";

export default defineConfig(({ mode }) => {
  // Local backend by default so a dev login never reaches production asset data.
  // To browse against production, put API_PROXY_TARGET=https://api.zerojae.cloud in frontend/.env.local.
  const apiProxyTarget = loadEnv(mode, process.cwd(), "").API_PROXY_TARGET || "http://localhost:8080";

  return {
    plugins: [react()],
    build: {
      rollupOptions: {
        output: {
          manualChunks(id) {
            if (
              id.includes("node_modules/recharts") ||
              id.includes("node_modules/d3-") ||
              id.includes("node_modules/victory-vendor")
            ) {
              return "vendor-charts";
            }
            if (
              id.includes("node_modules/react/") ||
              id.includes("node_modules/react-dom/") ||
              id.includes("node_modules/react-router")
            ) {
              return "vendor-react";
            }
          },
        },
      },
    },
    server: {
      proxy: {
        "/api": {
          target: apiProxyTarget,
          changeOrigin: true,
          secure: true,
        },
        "/velog/graphql": {
          target: "https://v3.velog.io",
          changeOrigin: true,
          secure: true,
          rewrite: (path) => path.replace("/velog/graphql", "/graphql"),
        },
      },
    },
  };
});
