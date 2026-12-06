#!/usr/bin/env bash
set -euo pipefail

password_dir=${SDU_RABBIT_PASSWORD_DIR:?Set the mounted RabbitMQ password directory}
identities=(student catalog enrollment billing analytics integration observer)
none='a^'
exchange=sdu.domain.events.v1

for identity in "${identities[@]}"; do
    if [[ ! -r "$password_dir/$identity" || -z "$(<"$password_dir/$identity")" ]]; then
        printf 'Missing or unreadable RabbitMQ password file for %s\n' "$identity" >&2
        exit 1
    fi
done

rabbitmqctl -q await_startup --timeout 45
rabbitmqctl -q import_definitions /opt/sdu/rabbitmq/definitions.json
existing_users="$(rabbitmqctl -q list_users | cut -f1)"

for identity in "${identities[@]}"; do
    user="sdu_$identity"
    if ! grep -Fqx -- "$user" <<<"$existing_users"; then
        rabbitmqctl -q add_user "$user" "$(<"$password_dir/$identity")"
    fi

    write="$none"
    read="$none"
    allowed_keys="$none"
    if [[ $identity != student && $identity != observer ]]; then
        read="^sdu\\.${identity}\\.events\\.v1$"
    fi

    case "$identity" in
        student) allowed_keys='^university\.student\.status-changed\.v1$' ;;
        catalog) allowed_keys='^university\.catalog\.(section-published|term-prepared)\.v1$' ;;
        enrollment) allowed_keys='^university\.enrollment\.(term-ready|term-opened|term-closed|created|cancelled)\.v1$' ;;
        billing) allowed_keys='^university\.billing\.(invoice-issued|payment-recorded)\.v1$' ;;
        integration)
            allowed_keys='^university\.integration\.status-changed\.v1$'
            read='^sdu\.integration\.(events|dlq)\.v1$'
            ;;
    esac
    if [[ $allowed_keys != "$none" ]]; then
        write='^sdu\.domain\.events\.v1$'
    fi

    if [[ $identity == observer ]]; then
        rabbitmqctl -q set_user_tags "$user" monitoring
    else
        rabbitmqctl -q set_user_tags "$user"
    fi
    rabbitmqctl -q set_permissions -p sdu "$user" "$none" "$write" "$read"
    rabbitmqctl -q set_topic_permissions -p sdu "$user" "$exchange" "$allowed_keys" "$none"
done

# Administration uses the local Erlang cookie. The default guest is loopback-only until removed.
if grep -Fxq guest <<<"$existing_users"; then
    rabbitmqctl -q delete_user guest
fi
touch /tmp/sdu-rabbit-ready
