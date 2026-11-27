# ADR-04 supplement — Keycloak database migration

Approved by the Project Owner on 2026-11-26 for T-006.

Flyway remains mandatory for SDU application databases. The explicit exception is `keycloak_db`, whose schema is managed by the Liquibase migrations bundled with the pinned Keycloak release.

Run Keycloak schema initialization and migration as a separate operation using `keycloak_migration`. Run the normal server with migration strategy `validate` using `keycloak_runtime`. Grant that role only CONNECT, schema USAGE and the DML privileges needed by the server. It cannot own the schema or its objects, perform DDL, assume the migration role or connect to other service databases.

T-006 verifies the pinned Keycloak release on PostgreSQL, covering schema initialization, runtime privilege enforcement, idempotent realm import, restart and JWT issuer, audience and authorization. ADR-04 database isolation and least privilege still apply.
