#!/usr/bin/env bash
set -euo pipefail
password_dir=${SDU_RABBIT_PASSWORD_DIR:?Set the mounted RabbitMQ password directory}
if [[ -s "$password_dir/quorum-observer" ]]; then
    bash /opt/sdu/rabbitmq/observer/install.sh --offline
fi
exec docker-entrypoint.sh rabbitmq-server
