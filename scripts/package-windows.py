#!/usr/bin/env python3
"""Cross-build a private Windows x64 portable package; native Windows tests remain required."""
import hashlib,json,os,shutil,subprocess,sys,tempfile
from pathlib import Path
from xml.etree import ElementTree
root=Path(__file__).resolve().parents[1]
assets=Path(os.environ.get('TYFI_WINDOWS_ASSETS',str(root/'.tools/windows-assets')))
project=root/'desktop/windows/Tyfi.csproj'
properties=ElementTree.parse(project).find('./PropertyGroup')
version=properties.findtext('Version')
output=root/'.tools/releases'/f'Tyfi-{version}-windows-x64'
app=output/'Tyfi'
app.mkdir(parents=True,exist_ok=True)
dotnet=os.environ.get('TYFI_DOTNET',str(assets/'dotnet/dotnet'))
subprocess.run([dotnet,'publish',str(project),'-c','Release','-r','win-x64','--self-contained','true','-o',str(app)],check=True)
for debug in app.glob('*.pdb'):debug.unlink()
resources=app/'resources';resources.mkdir(exist_ok=True)
with tempfile.TemporaryDirectory() as classes:
 subprocess.run(['javac','--add-modules','jdk.httpserver','-d',classes,str(root/'desktop/standalone/Standalone.java')],check=True)
 subprocess.run(['jar','--create','--file',str(resources/'standalone.jar'),'-C',classes,'.'],check=True)
shutil.copy(root/'backend/target/finance-0.1.0.jar',resources/'finance.jar')
if (resources/'frontend').exists():shutil.rmtree(resources/'frontend')
shutil.copytree(root/'frontend/dist',resources/'frontend')
java=next((assets/'java').iterdir());shutil.copytree(java,resources/'java',dirs_exist_ok=True)
pg=assets/'postgres/pgsql'
for name in ['bin','lib','share','doc']:shutil.copytree(pg/name,resources/'postgres'/name,dirs_exist_ok=True)
# PostgreSQL uses the VC runtime already redistributable with our bundled JRE.
for runtime in ['vcruntime140.dll','vcruntime140_1.dll','msvcp140.dll']:
 shutil.copy(java/'bin'/runtime,resources/'postgres/bin'/runtime)
for path in pg.glob('*.txt'):shutil.copy(path,resources/'postgres'/path.name)
shutil.copy(assets/'MicrosoftEdgeWebView2RuntimeInstallerX64.exe',resources/'MicrosoftEdgeWebView2RuntimeInstallerX64.exe')
notices=resources/'notices';notices.mkdir(exist_ok=True)
subprocess.run([sys.executable,str(root/'scripts/frontend-notices.py'),str(notices/'FRONTEND-NOTICES.txt')],check=True)
obj = project.parent / 'obj'
assets_manifest = json.loads((obj / 'project.assets.json').read_text(encoding='utf-8-sig'))
intermediate = obj / 'Release' / properties.findtext('TargetFramework') / 'win-x64'
published = json.loads((intermediate / 'Tyfi.deps.json').read_text(encoding='utf-8-sig'))
packages = {'microsoft.netcore.app.runtime.win-x64', 'microsoft.windowsdesktop.app.runtime.win-x64', 'microsoft.web.webview2'}
for library in published['libraries']:
    package, version_used = library.lower().removeprefix('runtimepack.').split('/', 1)
    if package not in packages:
        continue
    for package_root in assets_manifest['packageFolders']:
        folder = Path(package_root) / package / version_used
        if not folder.is_dir():
            continue
        for notice in folder.iterdir():
            if notice.is_file() and notice.name.lower().startswith(('license', 'notice', 'third-party-notice', 'thirdpartynotice')):
                shutil.copy(notice, notices / (package + '-' + notice.name))
        break
    else:
        raise SystemExit(f'Bundled dependency notices could not be found for {package} {version_used}')
    packages.remove(package)
if packages:
    raise SystemExit('Bundled dependencies missing from the publish manifest: ' + ', '.join(sorted(packages)))
if (root / 'LICENSE').is_file():
    shutil.copy(root / 'LICENSE', resources / 'TYFI-LICENSE.txt')
shutil.copy(root/'desktop/standalone/README.md',output/'READ-ME-FIRST.md')
manifest={'version':version,'platform':'windows-x64','publicReleaseSigned':False,'files':{}}
for path in app.rglob('*'):
 if path.is_file():manifest['files'][path.relative_to(app).as_posix()]=hashlib.sha256(path.read_bytes()).hexdigest()
(output/'build-manifest.json').write_text(json.dumps(manifest,indent=2))
archive=shutil.make_archive(str(output),'zip',output)
print('Built Windows portable preview:',archive)
