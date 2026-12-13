#!/usr/bin/env bash
set -euo pipefail
src=$(dirname "$0")
ebin=/opt/rabbitmq/plugins/sdu_quorum_observer-1.0.0/ebin
mkdir -p "$ebin"
ERL_LIBS=/opt/rabbitmq/plugins erlc -Werror -o "$ebin" "$src/sdu_quorum_observer.erl"
cp "$src/sdu_quorum_observer.app" "$ebin/"
rabbitmq-plugins enable "$@" sdu_quorum_observer
