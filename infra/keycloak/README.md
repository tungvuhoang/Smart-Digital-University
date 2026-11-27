# Keycloak provisioning

Use the Keycloak image from `infra/images.lock.env`. Mount this directory at `/opt/sdu/keycloak` and use `/bin/bash /opt/sdu/keycloak/keycloak.sh` as the container entrypoint.

1. With the Keycloak server stopped, run the entrypoint with `migration`. Set `KC_DB=postgres`, `KC_DB_URL` to the dedicated `keycloak_db` JDBC URL and supply the migration password through `KC_DB_PASSWORD`. Set `SDU_WEB_ORIGIN` to the HTTPS SPA origin. Supply the six `SDU_<SERVICE>_CLIENT_SECRET` values and four `SDU_<ROLE>_SEED_PASSWORD` values named in the entrypoint. The offline import initializes or updates the schema and skips the SDU realm when it already exists.
2. As `keycloak_migration`, apply `runtime-grants.sql` in `keycloak_db` with PostgreSQL `psql -X -v ON_ERROR_STOP=1`. Repeat after each schema migration so the runtime role can use new tables.
3. Run the entrypoint with `runtime`, the same database URL and the runtime password through `KC_DB_PASSWORD`. Set `KC_HOSTNAME` to the public HTTPS base URL and supply the TLS keystore at `KC_HTTPS_KEY_STORE_FILE` along with `KC_HTTPS_KEY_STORE_PASSWORD`. The discovery issuer is the configured base URL plus `/realms/sdu`.

The entrypoint accepts secrets as environment variables or as files named after those variables under `SDU_KEYCLOAK_SECRET_DIR`. Use separate secret mounts for migration and runtime. Seed accounts are for the test environment. Repeat the offline import when verifying bootstrap, and use authorized Keycloak administration for intentional changes to an existing realm.
