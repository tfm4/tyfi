#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
umask 077
mkdir -p backups
chmod 700 backups
docker compose run --rm --no-deps -T backup create
