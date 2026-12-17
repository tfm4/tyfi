#!/usr/bin/env python3
"""Build an isolated, source-independent Mac application. Never copies household data."""
import datetime,hashlib,json,os,plistlib,shutil,subprocess,sys
from pathlib import Path
root=Path(__file__).resolve().parents[1]
work=root/'.tools/standalone-build'
jdk=Path(os.environ.get('TYFI_JDK',str(root/'.tools/jdk-25.0.5+8/Contents/Home')))
pg=Path(os.environ.get('TYFI_POSTGRES',str(work/'postgres')))
version='0.5.4'
arch=subprocess.check_output(['uname','-m'],text=True).strip()
output=root/'.tools/releases'/('Tyfi-'+version+'-macos-'+arch)
app=output/'Tyfi.app';resources=app/'Contents/Resources';native=app/'Contents/MacOS'
resources.mkdir(parents=True,exist_ok=True);native.mkdir(parents=True,exist_ok=True)
def run(args,**kwargs):subprocess.run([str(a) for a in args],check=True,**kwargs)
if not (pg/'bin/postgres').exists():raise SystemExit('Build the verified PostgreSQL runtime first.')
run([jdk/'bin/javac','--add-modules','jdk.httpserver','-d',work/'release-classes',root/'desktop/standalone/Standalone.java'])
run([jdk/'bin/jar','--create','--file',resources/'standalone.jar','-C',work/'release-classes','.'])
if not (resources/'java/bin/java').exists():run([jdk/'bin/jlink','--add-modules','java.se,jdk.httpserver,jdk.unsupported,jdk.crypto.ec','--strip-debug','--no-header-files','--no-man-pages','--output',resources/'java'])
for folder in ['bin','lib','share']:
 shutil.copytree(pg/folder,resources/'postgres'/folder,dirs_exist_ok=True)
shutil.copy(root/'.tools/standalone-build/postgresql-17.12/COPYRIGHT',resources/'POSTGRESQL-LICENSE')
if (resources/'frontend').exists():shutil.rmtree(resources/'frontend')
shutil.copytree(root/'frontend/dist',resources/'frontend')
shutil.copy(root/'backend/target/finance-0.1.0.jar',resources/'finance.jar')
run([sys.executable,root/'scripts/frontend-notices.py',resources/'FRONTEND-NOTICES.txt'])
if (root / 'LICENSE').is_file():shutil.copy(root / 'LICENSE', resources / 'TYFI-LICENSE.txt')
# Relocate our own PostgreSQL libraries, retaining only system or bundle-relative dependencies.
for p in (resources/'postgres').rglob('*'):
 if not p.is_file() or p.is_symlink():continue
 desc=subprocess.check_output(['/usr/bin/file','-b',str(p)],text=True)
 if 'Mach-O' not in desc:continue
 lines=subprocess.check_output(['/usr/bin/otool','-L',str(p)],text=True).splitlines()[1:]
 for line in lines:
  dep=line.strip().split(' (')[0]
  if dep.startswith(str(pg)+'/'):
   target=resources/'postgres'/Path(dep).relative_to(pg)
   run(['/usr/bin/install_name_tool','-change',dep,'@loader_path/'+os.path.relpath(target,p.parent),p])
 if p.suffix in ['.dylib','.so']:run(['/usr/bin/install_name_tool','-id','@loader_path/'+p.name,p])
 run(['/usr/bin/codesign','--force','--sign','-',p],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
run(['xcrun','swiftc','-parse-as-library','-swift-version','5','-O','-target',arch+'-apple-macosx13.0','-module-cache-path',work/'swift-cache','-framework','Cocoa','-framework','WebKit',root/'desktop/macos/Tyfi.swift','-o',native/'Tyfi'])
iconset = work / 'Tyfi.iconset'
run(['xcrun', 'swift', '-module-cache-path', work / 'swift-cache', root / 'desktop/macos/Icon.swift', iconset])
run(['/usr/bin/iconutil', '-c', 'icns', iconset, '-o', resources / 'Tyfi.icns'])
shutil.copy(work/'postgresql-17.12/COPYRIGHT',resources/'postgres/LICENSE')
info={'CFBundleName':'Tyfi','CFBundleDisplayName':'Tyfi','CFBundleExecutable':'Tyfi','CFBundleIdentifier':'local.household.tyfi.standalone','CFBundleVersion':'12','CFBundleShortVersionString':version,'CFBundlePackageType':'APPL','CFBundleIconFile':'Tyfi.icns','LSMinimumSystemVersion':'13.0','NSHighResolutionCapable':True,'NSAppTransportSecurity':{'NSAllowsLocalNetworking':True},'LSApplicationCategoryType':'public.app-category.finance'}
with (app/'Contents/Info.plist').open('wb') as f:plistlib.dump(info,f)
identity=os.environ.get('TYFI_SIGN_IDENTITY','-')
run(['/usr/bin/codesign','--force','--deep','--sign',identity,app])
run(['/usr/bin/codesign','--verify','--deep','--strict',app])
manifest={'version':version,'platform':'macos-'+arch,'postgres':'17.12','runtime':'OpenJDK 25','signedIdentity':'ad-hoc' if identity=='-' else 'Developer ID supplied','notarized':False,'files':{}}
for p in resources.rglob('*'):
 if p.is_file() and not p.is_symlink():manifest['files'][str(p.relative_to(resources))]=hashlib.sha256(p.read_bytes()).hexdigest()
(output/'build-manifest.json').write_text(json.dumps(manifest,indent=2))
shutil.copy(root/'desktop/standalone/README.md',output/'READ-ME-FIRST.md')
print('Built standalone application:',app)
