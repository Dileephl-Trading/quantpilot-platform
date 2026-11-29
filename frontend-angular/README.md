# QuantPilot Angular frontend

This application runs alongside the React frontend. It uses the same Spring Boot API and session cookies.

Use Node.js 22. From this directory, run:

```sh
npm ci
npm start
```

Open http://localhost:4200. The development proxy forwards `/api` to port 8080. Update proxy.conf.json if your backend listens elsewhere. For the static build, run `npm run build` and serve dist/quantpilot/browser with a fallback to index.html and a same-origin /api proxy.

Choose Slate, Daylight, or Color vision from the theme selector. The preference is saved in this browser. Pages are in src/app/pages, reusable views are in src/app/components, and the API client is in src/app/core.
