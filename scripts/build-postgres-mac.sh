#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
root=$(pwd)
work="$root/.tools/standalone-build"
mkdir -p "$work"
# Build-time network only; end-user startup does not download database binaries.
curl -fL --retry 2 https://ftp.postgresql.org/pub/source/v17.12/postgresql-17.12.tar.bz2 -o "$work/postgresql-17.12.tar.bz2"
curl -fL https://ftp.postgresql.org/pub/source/v17.12/postgresql-17.12.tar.bz2.sha256 -o "$work/postgresql-17.12.tar.bz2.sha256"
(cd "$work" && shasum -a 256 -c postgresql-17.12.tar.bz2.sha256)
tar -xjf "$work/postgresql-17.12.tar.bz2" -C "$work"
cd "$work/postgresql-17.12"
MACOSX_DEPLOYMENT_TARGET=13.0 ./configure --prefix="$work/postgres" --without-icu --without-readline --without-lz4 --without-zstd CFLAGS='-O2 -mmacosx-version-min=13.0' LDFLAGS='-mmacosx-version-min=13.0'
make -j4
make install
