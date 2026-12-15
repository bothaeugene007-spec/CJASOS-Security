# Database

Target: PostgreSQL 15+ with PostGIS and pgcrypto enabled.

Apply migrations in numeric order after provisioning a dedicated CJASOS database. Never point this project at the Slip Vault Firebase project or database.

Required extensions:
```sql
CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE EXTENSION IF NOT EXISTS postgis;
```

The initial schema migration is `001_initial_safety_schema.sql`. Review it against the existing application migration history before applying to any non-empty database.