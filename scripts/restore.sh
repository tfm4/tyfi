#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
if [ "$#" -lt 2 ] || [ "$#" -gt 3 ] || [ "$2" != '--replace-current-database' ]; then
 echo 'Usage: scripts/restore.sh backups/file.tfb --replace-current-database [--allow-legacy-dump]' >&2
 exit 1
fi
legacy=false
if [ "$#" -eq 3 ]; then
 [ "$3" = '--allow-legacy-dump' ] || { echo 'Unknown restore option' >&2; exit 1; }
 legacy=true
fi
# Only a regular, non-symlink file immediately inside the local backups directory.
case "$1" in
 backups/*) name=${1#backups/} ;;
 *) echo 'Choose a file inside backups/.' >&2; exit 1 ;;
esac
case "$name" in ''|*/*|.*) echo 'Invalid backup filename.' >&2; exit 1 ;; esac
[ -f "$1" ] && [ ! -L "$1" ] && [ ! -L backups ] || { echo 'Backup file not found or unsafe path.' >&2; exit 1; }
# Preserve the current database before stopping writers. Never remove existing backups.
sh scripts/backup.sh
docker compose stop frontend backend backup
if [ "$legacy" = true ]; then
 if docker compose run --rm --no-deps -T backup restore --database finance --allow-legacy-dump < "$1"; then
  docker compose up -d backend frontend backup
 else
  echo 'Restore failed; application remains stopped. Database updates are transactional.' >&2
  exit 1
 fi
else
 if docker compose run --rm --no-deps -T backup restore --database finance < "$1"; then
  docker compose up -d backend frontend backup
 else
  echo 'Restore failed; application remains stopped. Database updates are transactional.' >&2
  exit 1
 fi
fi
