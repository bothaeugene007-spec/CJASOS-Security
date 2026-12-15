# Deployment guide

## Local smoke test

1. Install Docker Engine and Docker Compose.
2. Copy `.env.example` to `.env`.
3. Generate unique random values for `POSTGRES_PASSWORD`, `JWT_ACCESS_SECRET`, and `JWT_REFRESH_SECRET` (at least 32 random characters for each JWT secret).
4. Run:
   ```sh
   docker compose up --build -d
   docker compose logs -f api
   ```
5. Check `http://localhost:8080/health`; expected response is `{"status":"ok","database":"connected"}`.
6. Stop with `docker compose down`. Keep the database volume; use `docker compose down -v` only when intentionally deleting all local data.

## Before internet exposure

- Put the API behind HTTPS/TLS and a managed reverse proxy or gateway.
- Set a strict `CORS_ORIGIN`; do not leave it open to arbitrary browser origins.
- Use a managed secret store; never commit `.env` or credentials.
- Add a real rate limiter and account lockout backed by the database/edge gateway.
- Configure private object storage and pre-signed upload/download flows; the current API only registers metadata for objects already uploaded.
- Configure FCM/APNs and an SMS provider; notification delivery adapters are not yet wired.
- Configure a verified armed-response control-room endpoint and signed webhook worker; no police/ambulance API dispatch is implemented.
- Add monitoring, backups, restore drills, audit review and data-retention/deletion jobs.
- Complete penetration testing, privacy/legal review and physical-device testing.

**Not production-ready:** Do not rely on this deployment for real emergency response until all release gates in `ARCHITECTURE.md` have passed.
