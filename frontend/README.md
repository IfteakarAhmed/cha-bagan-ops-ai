# CHA-BAGAN OPS AI — Operator Console (`frontend/`)

React + TypeScript + Tailwind operator console (all timestamps displayed in BST `+06:00`, polling every 2 s).

## Switching between mock mode and the real backend API

Mock mode is enabled by default (`VITE_USE_MOCKS=true`) so the console runs without a backend.

To connect to the real backend API:

```bash
VITE_USE_MOCKS=false VITE_API_BASE=http://localhost:8080 npm run dev
```

Or edit `.env.development` / `.env.production`:

```env
VITE_USE_MOCKS=false
VITE_API_BASE=http://localhost:8080
```

- `VITE_API_BASE` defaults to `http://localhost:8080` (set it to `""` to use relative URLs through Vite's dev proxy).
- Real endpoints wired when `VITE_USE_MOCKS=false`: `GET /readyz`, `GET /services`, `GET /slo`, `PUT /slo`, `GET /scenarios`, `POST /scenarios/replay`, `GET /scenarios/{datasetId}/indicator`, `GET /scenarios/{datasetId}/attribution`, `GET /scenarios/{datasetId}/impact`, `GET /observations`, `GET /incidents`, `GET /incidents/{id}`, `GET /incidents/{id}/timeline`, `GET /history/{id}`, `PATCH /incidents/{id}`, and lifecycle actions (`POST /incidents/{id}/{approvals,actions,verification,closure,escalation,resume,reopen}`).
- Only panels without a backend endpoint yet (Scenario Runner pipeline stage progress) keep a `mock` badge in mock mode.

## Commands

```bash
npm run dev
npm run build
npm run lint
```
