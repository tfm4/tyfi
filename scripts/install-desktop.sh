#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
[ "$(uname -s)" = Darwin ] || { echo 'This desktop package requires macOS.' >&2; exit 1; }
project=$(pwd -P)
build_dir="$project/.tools/desktop"
mkdir -p "$build_dir/Tyfi.app/Contents/MacOS" "$build_dir/Tyfi.app/Contents/Resources" "$build_dir/swift-cache"
xcrun swiftc -parse-as-library -swift-version 5 -O -target "$(uname -m)-apple-macosx13.0" -module-cache-path "$build_dir/swift-cache" -framework Cocoa -framework WebKit desktop/macos/Tyfi.swift -o "$build_dir/Tyfi.app/Contents/MacOS/Tyfi"
xcrun swift -module-cache-path "$build_dir/swift-cache" desktop/macos/Icon.swift "$build_dir/Tyfi.iconset"
/usr/bin/iconutil --convert icns "$build_dir/Tyfi.iconset" --output "$build_dir/Tyfi.app/Contents/Resources/Tyfi.icns"
cp desktop/macos/start-services.sh "$build_dir/Tyfi.app/Contents/Resources/"
printf '%s\n' "$project" > "$build_dir/Tyfi.app/Contents/Resources/project-path.txt"
/usr/bin/python3 - "$build_dir/Tyfi.app" <<'PY'
import plistlib,sys
from pathlib import Path
app=Path(sys.argv[1])
info={'CFBundleIconFile':'Tyfi.icns','CFBundleName':'Tyfi','CFBundleDisplayName':'Tyfi','CFBundleExecutable':'Tyfi','CFBundleIdentifier':'local.household.tyfi','CFBundleVersion':'1','CFBundleShortVersionString':'0.1.0','CFBundlePackageType':'APPL','LSMinimumSystemVersion':'13.0','NSHighResolutionCapable':True,'NSAppTransportSecurity':{'NSAllowsLocalNetworking':True},'LSApplicationCategoryType':'public.app-category.finance'}
with (app/'Contents/Info.plist').open('wb') as f:plistlib.dump(info,f)
PY
chmod +x "$build_dir/Tyfi.app/Contents/MacOS/Tyfi" "$build_dir/Tyfi.app/Contents/Resources/start-services.sh"
/usr/bin/codesign --force --sign - "$build_dir/Tyfi.app"
/usr/bin/python3 - "$build_dir/Tyfi.app" <<'PY'
import plistlib,shutil,sys
from pathlib import Path
source=Path(sys.argv[1]);dest=Path.home()/'Desktop/Tyfi.app'
if dest.exists():
 with (dest/'Contents/Info.plist').open('rb') as f: existing=plistlib.load(f)
 if existing.get('CFBundleIdentifier')!='local.household.tyfi':raise SystemExit('Desktop/Tyfi.app already exists and belongs to another app.')
shutil.copytree(source,dest,dirs_exist_ok=True)
print(f'Installed: {dest}')
PY
