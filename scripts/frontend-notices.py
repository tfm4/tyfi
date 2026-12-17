#!/usr/bin/env python3
"""Retain installed production package notices in offline desktop distributions."""
import json
import shutil
import subprocess
import sys
from pathlib import Path

root = Path(__file__).resolve().parents[1]
result = subprocess.run(
    [shutil.which('npm') or 'npm', '--prefix', str(root / 'frontend'), 'ls', '--omit=dev', '--all', '--parseable'],
    check=True, capture_output=True, text=True,
)
notices = []
seen = set()
for line in result.stdout.splitlines():
    package = Path(line)
    if package == root / 'frontend':
        continue
    manifest = json.loads((package / 'package.json').read_text())
    identity = manifest['name'] + '@' + manifest['version']
    if identity in seen:
        continue
    seen.add(identity)
    notices.append('\n' + identity + '\nLicense: ' + str(manifest.get('license', 'See package notice')))
    for file in sorted(package.iterdir()):
        if file.is_file() and file.name.lower().startswith(('license', 'licence', 'copying', 'notice', 'copyright')):
            notices.append(file.name + '\n' + file.read_text(errors='replace'))
Path(sys.argv[1]).write_text('\n\n'.join(notices), encoding='utf-8')
