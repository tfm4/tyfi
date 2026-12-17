#!/usr/bin/env python3
"""Local recovery: update the existing bind-mounted secret inode, then run offline recovery."""
from pathlib import Path
import getpass
import os
import stat
import subprocess
import sys


def main():
    root = Path(__file__).resolve().parent.parent
    password = getpass.getpass('New household password (14+ characters): ')
    if len(password) < 14 or not password.strip() or len(password.encode('utf-8')) > 72:
        raise ValueError('Password must have at least 14 characters and at most 72 UTF-8 bytes.')
    if password != getpass.getpass('Confirm password: '):
        raise ValueError('Passwords did not match.')
    folder = root / 'secrets'
    if folder.is_symlink() or not folder.is_dir():
        raise ValueError('Expected the local secrets directory.')
    os.chmod(folder, 0o700)
    descriptor = os.open(folder / 'household_password', os.O_WRONLY | os.O_NOFOLLOW)
    with os.fdopen(descriptor, 'w') as secret:
        info = os.fstat(secret.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_nlink != 1:
            raise ValueError('Expected an owned regular password secret file.')
        os.fchmod(secret.fileno(), 0o600)
        secret.seek(0)
        secret.truncate()
        secret.write(password)
        secret.flush()
        os.fsync(secret.fileno())
    result = subprocess.run([
        'docker', 'compose', 'exec', '-T', 'backend', 'java', '-jar', '/app/app.jar',
        '--reset-household-password',
    ], cwd=root, check=False)
    if result.returncode:
        raise ValueError('Recovery failed; the password secret was updated. Check the backend and retry.')


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError):
        sys.exit('Password recovery failed. Check input, the local secret file, and backend availability.')
