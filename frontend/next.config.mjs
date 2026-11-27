// Same-origin proxy: the browser only talks to this Next server (one public hostname, e.g. a Cloudflare Tunnel),
// which forwards /api/* and /ws/* to the backend. BACKEND_INTERNAL_URL is read when `next build` runs.
const backend = (process.env.BACKEND_INTERNAL_URL || "http://127.0.0.1:8000").replace(/\/+$/, "");

/** @type {import('next').NextConfig} */
const nextConfig = {
  reactStrictMode: true,
  output: "standalone",
  async rewrites() {
    return [
      { source: "/api/:path*", destination: `${backend}/api/:path*` },
      { source: "/ws/:path*", destination: `${backend}/ws/:path*` },
    ];
  },
};
export default nextConfig;
