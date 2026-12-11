import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      '/api': {
        // Use IPv4 loopback explicitly to avoid Windows localhost resolving to ::1
        // while Spring Boot is listening on IPv4.
        target: 'http://127.0.0.1:8080',
        changeOrigin: true,
      },
    },
  },
});
