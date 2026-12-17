#!/usr/bin/env python3
"""Authenticated local PostgreSQL backups. Plaintext staging stays in container tmpfs."""
import argparse
import base64
import datetime
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import time

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

MAGIC = b'TYFI-BACKUP\x00\x01'
LEGACY_MAGIC = b'HEARTH-BACKUP\x00\x01'
CHUNK = 1024 * 1024
KEY_FILE = Path('/run/secrets/backup_key')
DATABASES = ('finance', 'finance_restore_check')


def key():
    raw = base64.b64decode(KEY_FILE.read_bytes().strip(), validate=True)
    if len(raw) != 32:
        raise ValueError('Invalid backup key')
    return raw


def encrypt(source, destination, secret):
    nonce = os.urandom(12)
    header = MAGIC + nonce
    cipher = Cipher(algorithms.AES(secret), modes.GCM(nonce)).encryptor()
    cipher.authenticate_additional_data(header)
    destination.write(header)
    while chunk := source.read(CHUNK):
        destination.write(cipher.update(chunk))
    destination.write(cipher.finalize())
    destination.write(cipher.tag)


def decrypt(source, destination, secret):
    magic = source.read(len(MAGIC))
    if magic != MAGIC:
        if not LEGACY_MAGIC.startswith(magic):
            raise ValueError('Unsupported backup format')
        magic += source.read(len(LEGACY_MAGIC) - len(magic))
        if magic != LEGACY_MAGIC:
            raise ValueError('Unsupported backup format')
    nonce = source.read(12)
    if len(nonce) != 12:
        raise ValueError('Truncated backup')
    cipher = Cipher(algorithms.AES(secret), modes.GCM(nonce)).decryptor()
    cipher.authenticate_additional_data(magic + nonce)
    tail = b''
    while chunk := source.read(CHUNK):
        tail += chunk
        if len(tail) > 16:
            destination.write(cipher.update(tail[:-16]))
            tail = tail[-16:]
    if len(tail) != 16:
        raise ValueError('Truncated backup')
    destination.write(cipher.finalize_with_tag(tail))


def pg_environment():
    env = os.environ.copy()
    env['PGPASSWORD'] = Path('/run/secrets/db_admin_password').read_text().strip()
    return env


def dump(destination):
    # pg_dump emits only into the encryptor; no plaintext dump is saved.
    with subprocess.Popen(['pg_dump', '-h', 'db', '-U', 'postgres', '-d', 'finance',
                           '--format=custom'], stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL, env=pg_environment()) as process:
        try:
            encrypt(process.stdout, destination, key())
        except BaseException:
            process.kill()
            process.wait()
            raise
        if process.wait() != 0:
            raise RuntimeError('Database backup failed')


def create():
    folder = Path('/backups')
    folder.mkdir(mode=0o700, exist_ok=True)
    folder.chmod(0o700)
    stamp = datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%dT%H%M%SZ')
    final = folder / ('tyfi-' + stamp + '-' + secrets.token_hex(8) + '.tfb')
    partial = Path(str(final) + '.partial')
    with partial.open('xb') as destination:
        os.chmod(partial, 0o600)
        dump(destination)
        destination.flush()
        os.fsync(destination.fileno())
    # Unique random names, exclusive partial creation; existing backups are never removed.
    os.link(partial, final)
    partial.unlink()
    print('Encrypted backup saved: backups/' + final.name, flush=True)


def restore(source, database, legacy=False):
    if database not in DATABASES:
        raise ValueError('Unsupported database target')
    # No pg_restore process starts until the entire GCM tag has been verified.
    # pg_restore inherits the descriptor, not Python's buffered stream position.
    with tempfile.TemporaryFile(dir='/tmp', buffering=0) as verified:
        if legacy:
            prefix = source.read(5)
            if prefix != b'PGDMP':
                raise ValueError('Expected an explicit legacy custom-format dump')
            verified.write(prefix)
            while chunk := source.read(CHUNK):
                verified.write(chunk)
        else:
            decrypt(source, verified, key())
        verified.seek(0)
        if verified.read(5) != b'PGDMP':
            raise ValueError('Expected a PostgreSQL custom-format dump')
        verified.seek(0)
        subprocess.run(['pg_restore', '-h', 'db', '-U', 'postgres', '-d', database,
                        '--clean', '--if-exists', '--no-owner', '--single-transaction',
                        '--exit-on-error'], stdin=verified, stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL, env=pg_environment(), check=True)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('create', 'dump', 'restore', 'loop'))
    parser.add_argument('--database', choices=DATABASES, default='finance')
    parser.add_argument('--allow-legacy-dump', action='store_true')
    args = parser.parse_args()
    if args.command == 'restore':
        restore(sys.stdin.buffer, args.database, args.allow_legacy_dump)
    elif args.command == 'dump':
        dump(sys.stdout.buffer)
    elif args.command == 'create':
        create()
    else:
        while True:
            try:
                create()
            except Exception:
                print('Encrypted local backup failed; incomplete encrypted files retained.', file=sys.stderr, flush=True)
            time.sleep(86400)


if __name__ == '__main__':
    try:
        main()
    except Exception:
        sys.exit('Backup operation failed. Check local keys, database availability, and backup integrity.')
