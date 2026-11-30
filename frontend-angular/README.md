# QuantPilot Angular frontend

This application runs alongside the React frontend. It uses the same Spring Boot API and session cookies.

Use Node.js 22. From this directory, run:

```sh
npm ci
npm start
```

Open http://localhost:4200. The development proxy forwards `/api` to port 8080. Update proxy.conf.json if your backend listens elsewhere. For the static build, run `npm run build` and serve dist/quantpilot/browser with a fallback to index.html and a same-origin /api proxy.

Choose Slate, Daylight, or Color vision from the theme selector. The preference is saved in this browser. Pages are in src/app/pages, reusable views are in src/app/components, and the API client is in src/app/core.

## Docker Compose

From the repository root, using the existing Compose `.env`:

```sh
docker compose --profile angular up --build -d
```

Angular is at http://127.0.0.1:8081 and React is at http://127.0.0.1:8080.
Both frontends use the same backend and PostgreSQL service. Angular's Nginx
proxies `/api/` to the backend and supports direct navigation to Angular routes.
If Kite's configured redirect URL points to React, the OAuth callback uses
that configured URL.
