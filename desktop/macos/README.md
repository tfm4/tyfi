# Tyfi for macOS

The native Cocoa/WebKit shell opens the existing local dashboard in its own window. It reuses the same Compose project, database and household login as the browser app. No Electron, hosted service or additional financial database is introduced.

## Install or update

From the repository root:

```sh
sh scripts/install-desktop.sh
```

Quit Tyfi before reinstalling or updating the bundle. This compiles for the current Mac architecture (macOS 13+) using Apple Command Line Tools, generates the Tyfi icon, ad-hoc signs the bundle, and installs `~/Desktop/Tyfi.app`. The local build is also retained under ignored `.tools/desktop/`. No financial records, passwords, provider tokens or database credentials are copied into the app bundle. This is a local build, not an Apple-notarized distribution installer.

Double-click Tyfi on the Desktop. You may drag it to the Dock or move the bundle into Applications. Keep the project directory in place: the app stores its absolute path in `Contents/Resources/project-path.txt`. Reinstall after moving the project directory. On another computer, install Docker Desktop, set up the project and secrets, and build the Compose images before building the desktop shell.

## Behavior

- Starts Docker Desktop if necessary, waits for the daemon, and starts the existing `household-finance` stack with its health checks. Normal launches use installed images and do not rebuild or download application dependencies.
- Displays a loading view, actionable startup errors and a retry control.
- Uses a persistent WebKit session store. The initial desktop login is separate from a browser's cookie store; the household username/password are unchanged.
- Allows only the local `http://127.0.0.1:8080` origin and its blob downloads inside the window. User-clicked HTTPS links open in the system browser. There is no JavaScript-to-native shell or filesystem bridge.
- Provides native CSV upload, export save panels and JavaScript prompt/confirmation dialogs. Export destinations must be new filenames so existing exports are not silently overwritten.
- Includes standard Copy/Paste/Select All, Reload Dashboard and Open in Browser menu items.
- Closing the window or quitting Tyfi leaves Docker services, synchronization and backups running. To stop the whole stack, run `docker compose stop` from the project directory. Do not stop Docker itself if you want scheduled local work to continue.

## Verification

```sh
sh -n scripts/install-desktop.sh desktop/macos/start-services.sh
codesign --verify --deep --strict ~/Desktop/Tyfi.app
~/Desktop/Tyfi.app/Contents/MacOS/Tyfi --smoke-test
```

The smoke test opens a native window, starts/checks local services, verifies that the React root renders inside WebKit, then exits. It does not log in, export data, change financial records, or stop services. GUI execution must run in a logged-in macOS desktop session. Existing backend/frontend/browser tests remain the application behavior checks; the wrapper does not modify their code.

Native download handling follows [Apple's WKDownloadDelegate contract](https://developer.apple.com/documentation/webkit/wkdownloaddelegate).

Verified on this Mac: native build, bundle metadata validation, code-signature verification, shell syntax and installed-app WebKit rendering smoke test all passed.
