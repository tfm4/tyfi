#!/usr/bin/env python3
"""Generate secrets once without printing any secret values."""
from pathlib import Path
import getpass, os, secrets, base64, sys
root=Path(__file__).resolve().parent.parent
backups=root/'backups'
backups.mkdir(mode=0o700,exist_ok=True)
os.chmod(backups,0o700)
folder=root/'secrets'
folder.mkdir(mode=0o700,exist_ok=True)
os.chmod(folder,0o700)
values={'db_admin_password':lambda:secrets.token_hex(32),'db_app_password':lambda:secrets.token_hex(32),'token_key':lambda:base64.b64encode(secrets.token_bytes(32)).decode(),'backup_key':lambda:base64.b64encode(secrets.token_bytes(32)).decode()}
for name,generate in values.items():
 p=folder/name
 if not p.exists():
  with os.fdopen(os.open(p,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'w') as f:f.write(generate())
p=folder/'household_password'
if not p.exists():
 password=secrets.token_urlsafe(24) if '--generate-password' in sys.argv else getpass.getpass('Choose the household password (14+ characters): ')
 if len(password.strip())<14:raise SystemExit('Password must contain at least 14 characters.')
 if '--generate-password' not in sys.argv and password!=getpass.getpass('Confirm password: '):raise SystemExit('Passwords did not match.')
 with os.fdopen(os.open(p,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'w') as f:f.write(password.strip())
for p in folder.iterdir():
 if p.is_file():os.chmod(p,0o600)
print('Local secrets are ready. Start with: docker compose up --build -d')
print('Keep a protected separate copy of secrets/backup_key; losing it makes encrypted backups unrecoverable.')

config=root/'.env'
if not config.exists():
 config.write_text(f"LOCAL_UID={os.getuid()}\nLOCAL_GID={os.getgid()}\n")
 os.chmod(config,0o600)
