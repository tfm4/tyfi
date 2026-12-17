#!/usr/bin/env python3
"""Audit the actual ZIP and mounted DMG; does not claim native Windows execution."""
import hashlib
import json
import struct
import sys
import zipfile
from pathlib import Path, PurePosixPath

def digest_file(stream):
    digest=hashlib.sha256()
    for chunk in iter(lambda:stream.read(1024*1024), b''):
        digest.update(chunk)
    return digest.hexdigest()

release = Path(sys.argv[1])
mount = Path(sys.argv[2])
mac = mount / 'Tyfi.app/Contents/Resources'
checksum_file = release / 'SHA256SUMS.txt'
for line in checksum_file.read_text().splitlines():
    digest, name = line.split(maxsplit=1)
    assert digest_file((release / name.lstrip('*')).open('rb')) == digest, name
manifest = json.loads((mount / 'build-manifest.json').read_text())
for name, digest in manifest['files'].items():
    with (mac / name).open('rb') as stream:
        assert digest_file(stream) == digest, name
with zipfile.ZipFile(release / f"Tyfi-{manifest['version']}-windows-x64.zip") as archive:
    assert archive.testzip() is None, 'ZIP CRC failure'
    names = archive.namelist()
    assert all(not PurePosixPath(n).is_absolute() and '..' not in PurePosixPath(n).parts for n in names)
    win_manifest_name = next(n for n in names if n.endswith('build-manifest.json'))
    win_manifest = json.loads(archive.read(win_manifest_name))
    prefix = win_manifest_name.removesuffix('build-manifest.json') + 'Tyfi/'
    for name, digest in win_manifest['files'].items():
        with archive.open(prefix + name.replace('\\', '/')) as stream:
            assert digest_file(stream) == digest, name
    for name in names:
        assert '/secrets/' not in name and '/database/' not in name and '/backups/' not in name, name
        assert not name.endswith(('.tfb', '.hfb', '.pdb', 'PG_VERSION')), name
    resources = prefix + 'resources/'
    for name in ['finance.jar', 'standalone.jar']:
        assert archive.read(resources + name) == (mac / name).read_bytes(), 'Shared code differs: ' + name
    for file in (mac / 'frontend').rglob('*'):
        if file.is_file():
            name = 'frontend/' + file.relative_to(mac / 'frontend').as_posix()
            assert archive.read(resources + name) == file.read_bytes(), name
    for name in ['Tyfi.exe', 'resources/java/bin/java.exe', 'resources/postgres/bin/postgres.exe', 'resources/postgres/bin/pg_restore.exe']:
        data = archive.read(prefix + name)
        offset = struct.unpack_from('<I', data, 60)[0]
        assert data[:2] == b'MZ' and data[offset:offset+4] == b'PE\0\0', name
        assert struct.unpack_from('<H', data, offset+4)[0] == 0x8664, 'Not Windows x64: ' + name
    for name in ['vcruntime140.dll', 'vcruntime140_1.dll', 'msvcp140.dll']:
        assert resources + 'postgres/bin/' + name in names, name
    lock = json.loads((Path(__file__).resolve().parent / 'runtime-lock.json').read_text())
    installer = resources + 'MicrosoftEdgeWebView2RuntimeInstallerX64.exe'
    assert archive.getinfo(installer).file_size > 100_000_000, 'Offline runtime missing'
    assert hashlib.sha256(archive.read(installer)).hexdigest() == lock['webviewWindows']['sha256']
    assert any(n.endswith('FRONTEND-NOTICES.txt') for n in names)
print(f'PASS: release SHA-256, DMG {len(manifest["files"])} file hashes, ZIP CRC and {len(win_manifest["files"])} file hashes.')
print('PASS: Windows x64 headers, VC dependencies, pinned offline WebView2, notices, and absent household data.')
print('PASS: Java application/supervisor and frontend are identical across packages. Windows native execution remains separate.')
