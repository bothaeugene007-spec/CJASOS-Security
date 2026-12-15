# CJASOS API

Node.js 20+, TypeScript, Express and PostgreSQL/PostGIS.

## Run locally
1. Create a dedicated PostgreSQL database and apply `../database/001_initial_safety_schema.sql`.
2. Copy `.env.example` to `.env` and generate independent secrets.
3. `npm install`, `npm run dev`.

## Implemented starter endpoints
- `GET /health`
- `POST /v1/auth/register`
- `POST /v1/auth/login`
- `POST /v1/auth/refresh`
- `POST /v1/workspaces`
- `POST /v1/workspaces/:workspaceId/incidents/auto-voice-trigger`

The starter intentionally does not send real emergency calls. Provider dispatch requires a verified security-company integration and explicit workspace configuration. Push/SMS and object-storage adapters are separate deployment tasks.


CI runs on pushes affecting this directory. The backend package no longer depends on the invalid `@types/helmet` stub; Helmet ships its own TypeScript definitions.
