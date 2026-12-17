#!/usr/bin/env python3
"""Test a relocated packaged app with synthetic data; never opens a household directory."""
import argparse
import json
import os
import secrets
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument('--app', required=True, type=Path)
parser.add_argument('--stress', action='store_true')
args = parser.parse_args()
parent = root / '.tools/package-tests'
parent.mkdir(parents=True, exist_ok=True)
fixture = Path(tempfile.mkdtemp(prefix='Tyfi München ', dir=parent))
fixture.chmod(0o700)
app = fixture / 'Relocated Tyfi.app'
shutil.copytree(args.app, app, symlinks=True)
resources = app / 'Contents/Resources'
jdk = Path(os.environ.get('TYFI_JDK', str(root / '.tools/jdk-25.0.5+8/Contents/Home')))
classes = fixture / 'classes'
classes.mkdir()
subprocess.run([str(jdk / 'bin/javac'), '--add-modules', 'jdk.httpserver', '-cp', str(resources / 'standalone.jar'), '-d', str(classes), str(root / 'desktop/standalone/RuntimeTest.java'), str(root / 'desktop/standalone/StressTest.java')], check=True)
results = {}
for name in ['RuntimeTest'] + (['StressTest'] if args.stress else []):
    started = time.monotonic()
    with (fixture / (name + '.log')).open('w') as output:
        subprocess.run([str(resources / 'java/bin/java'), '--add-modules', 'jdk.httpserver', '-cp', str(resources / 'standalone.jar') + os.pathsep + str(classes), 'local.household.desktop.' + name, str(resources), str(fixture / name)], check=True, stdout=output, stderr=subprocess.STDOUT, timeout=1200)
    results[name] = {'passed': True, 'seconds': round(time.monotonic() - started, 2)}
    print(name, 'passed and exited cleanly', flush=True)
data = fixture / 'native household'
(data / 'secrets').mkdir(parents=True)
password = data / 'secrets/household_password'
password.write_text(secrets.token_urlsafe(32))
password.chmod(0o600)
for cycle in range(3):
    started = time.monotonic()
    output = subprocess.run([str(app / 'Contents/MacOS/Tyfi'), '--smoke-test', '--standalone-data=' + str(data)], check=True, capture_output=True, text=True, timeout=180)
    assert 'Native WebKit dashboard smoke test passed.' in output.stdout
    assert not (data / 'database/postmaster.pid').exists(), 'Database survived native quit'
    assert not (data / 'runtime/address').exists(), 'Runtime survived native quit'
    results['nativeCycle' + str(cycle + 1)] = {'passed': True, 'seconds': round(time.monotonic() - started, 2)}
    print('Native render/restart/shutdown cycle', cycle + 1, 'passed', flush=True)
(fixture / 'results.json').write_text(json.dumps(results, indent=2))
print('PASS: relocated package; synthetic-only fixtures and results:', fixture)
