#!/bin/sh
set -eu
# Compatibility entry point; scheduling and encryption live in the backup image.
exec python3 /opt/backup/backup.py loop
