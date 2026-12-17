#!/bin/sh
set -eu
PATH=/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin
export PATH
resources=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
project=$(cat "$resources/project-path.txt")
[ -f "$project/compose.yaml" ] || exit 10
cd "$project"
for secret in db_app_password db_admin_password household_password token_key; do
    [ -s "secrets/$secret" ] || exit 13
done
if command -v docker >/dev/null 2>&1; then
    docker_bin=$(command -v docker)
elif [ -x /Applications/Docker.app/Contents/Resources/bin/docker ]; then
    docker_bin=/Applications/Docker.app/Contents/Resources/bin/docker
else
    exit 11
fi
if ! "$docker_bin" info >/dev/null 2>&1; then
    /usr/bin/open -g -a Docker >/dev/null 2>&1 || exit 11
    attempt=0
    until "$docker_bin" info >/dev/null 2>&1; do
        attempt=$((attempt + 1))
        [ "$attempt" -lt 60 ] || exit 12
        sleep 2
    done
fi
# Images are built by the installer. Normal launches do not fetch or rebuild dependencies.
"$docker_bin" compose -p household-finance up -d --no-build --wait --wait-timeout 120 >/dev/null 2>&1 || exit 15
/usr/bin/curl --noproxy '*' -fsS --max-time 10 http://127.0.0.1:8080/health >/dev/null 2>&1 || exit 15
