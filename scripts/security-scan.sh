#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
npm --prefix frontend audit --audit-level=high
# rootfs is intentional: Trivy filesystem mode skips packaged Java archives.
trivy rootfs --disable-telemetry --skip-version-check --scanners vuln --severity HIGH,CRITICAL --exit-code 1 backend/target
