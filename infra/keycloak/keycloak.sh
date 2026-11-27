#!/usr/bin/env bash
set -euo pipefail

config=/opt/sdu/keycloak
load_secret() {
    local variable=$1 file
    file="${SDU_KEYCLOAK_SECRET_DIR:-/run/secrets/sdu-keycloak}/$variable"
    if [[ -z ${!variable:-} && -r "$file" ]]; then
        printf -v "$variable" '%s' "$(<"$file")"
    fi
    if [[ -z ${!variable:-} ]]; then
        printf 'Missing Keycloak configuration: %s\n' "$variable" >&2
        exit 1
    fi
    export "$variable"
}

case "${1:-}" in
    migration)
        export KC_DB_USERNAME=keycloak_migration
        ;;
    runtime)
        export KC_DB_USERNAME=keycloak_runtime
        ;;
    *)
        printf 'Expected migration or runtime\n' >&2
        exit 2
        ;;
esac

load_secret KC_DB_PASSWORD
if [[ $1 == migration ]]; then
    : "${SDU_WEB_ORIGIN:?Set the HTTPS web origin}"
    [[ "$SDU_WEB_ORIGIN" == https://* ]] || exit 2
    for service in STUDENT CATALOG ENROLLMENT BILLING ANALYTICS INTEGRATION; do
        load_secret "SDU_${service}_CLIENT_SECRET"
    done
    for role in STUDENT ACADEMIC_ADMIN FINANCE_ADMIN SYSTEM_ADMIN; do
        load_secret "SDU_${role}_SEED_PASSWORD"
    done
    exec /opt/keycloak/bin/kc.sh import --file "$config/sdu-realm.json" --override=false \
        --spi-connections-jpa--quarkus--migration-strategy=update
fi

: "${KC_HOSTNAME:?Set the public HTTPS Keycloak base URL}"
[[ "$KC_HOSTNAME" == https://* ]] || exit 2
load_secret KC_HTTPS_KEY_STORE_PASSWORD
exec /opt/keycloak/bin/kc.sh start --http-enabled=false --health-enabled=true \
    --https-key-store-file="${KC_HTTPS_KEY_STORE_FILE:-$config/tls.p12}" \
    --spi-connections-jpa--quarkus--migration-strategy=validate \
    --spi-connections-jpa--quarkus--initialize-empty=false
