# Standalone desktop packaging

The standalone builds target Apple Silicon macOS 13+ and Windows x64. The packages bundle Java and PostgreSQL. Windows also bundles the .NET runtime and a Microsoft offline WebView2 installer. The [desktop test results](DESKTOP_TEST_RESULTS.md) record the tested build and platform for each check.

## Build

From the repository root, build the frontend (`npm --prefix frontend ci` and `npm --prefix frontend run build`) and backend (`mvn -f backend/pom.xml package`, Java 25). Run `mvn -f backend/pom.xml verify` separately with Docker available for the integration tests. Keep build output out of source control.

On Mac, run `sh scripts/build-postgres-mac.sh`, then `python3 scripts/package-mac.py`. Set `TYFI_JDK` to the Java 25 JDK and optionally `TYFI_POSTGRES` to the private PostgreSQL prefix. The default paths match this development installation. The PostgreSQL source checksum is verified against its official checksum file; the build uses system zlib and targets macOS 13. The packaging script relocates PostgreSQL dependencies, bundles a jlink runtime and applies a local ad-hoc signature. A developer identity alone is insufficient for public distribution: hardened-runtime configuration and notarization still require separate validation.

On Windows, install build-time Java 25, Maven, Node, Python and the .NET 10 SDK. Build the application and run `./scripts/package-windows.ps1` from native PowerShell. Runtime downloads are locked by SHA-256 in `scripts/runtime-lock.json`. The WebView2 offline installer also requires a valid Microsoft Authenticode signature. The Windows project version determines the portable ZIP and installer filenames. Install Inno Setup 6 and pass `-RequireInstaller` to require the per-user setup executable as well as the ZIP. Install the program files under an ASCII path to accommodate the bundled PostgreSQL initializer. Spaces in the program path are supported.

All output is under `.tools/releases`. Packages contain program files and license notices; household databases, keys, backups and source credentials are never copied. Preserve runtime notices, including PostgreSQL, Java and .NET/WebView2. Runtime lock changes require source verification and updated dependency scans. No automatic updater or public upload occurs during local packaging.

## Runtime and recovery

The native shell prompts for the first household password. The private Java supervisor creates owner-only files, initializes a bundled PostgreSQL cluster and binds database/backend/control listeners to dynamically selected loopback ports. It holds an exclusive installation lock. The control endpoint requires a random file-protected token and exact local Host header; it has no browser/native JavaScript bridge. API sessions and CSRF remain enforced. Shutdown stops only the child services owned by that instance.

Data is separate from the program: `~/Library/Application Support/Tyfi` on Mac; `%LOCALAPPDATA%/Tyfi` on Windows. Upgrades use the previous preview's data directory when the new one is absent. Windows upgrades keep the existing installer identity and program location. Windows restricts the data/secrets ACL to the current user; macOS uses owner-only modes. Disk encryption remains the operating system's responsibility. Native menus expose encrypted backup, restore/import, password reset and the data directory. Automatic backups run while the app is open. Quitting stops scheduled work.

Restore authenticates AES-GCM before database work and accepts current `.tfb` and previous `.hfb` backups up to 256 MiB. Before applying the schema replacement, Tyfi saves an encrypted backup of the current household and records which backup and token key to use for recovery. A restore succeeds after the replacement database passes migration and the backend health check. If activation fails, Tyfi restores the prior database and key and restarts the backend. On launch after an interrupted restore, Tyfi uses the same recovery record before starting the backend. Verify recovery on a disposable household. Preserve the original backup key and token root key for migration.

## Release gates

- Mac: standalone native-renderer smoke and real bundled PostgreSQL tests must pass. Recovery tests cover backup/tamper rejection, older-schema migration, future-schema rollback, password reset, persistent restart and single-instance safety. Run against a new disposable directory, never a household directory.
- Windows: run the manual `Windows standalone validation` workflow on native Windows x64. It exercises the extracted ZIP and installed app, including a retained-data upgrade and uninstall in an isolated user environment. Pass the full commit SHA of an earlier backend to `upgrade_from` to verify an upgrade of its database. A separate first-use walkthrough on Windows covers the interactive installer and household setup prompts. The workflow uploads no preview by default. To download a package, set `preview_artifact` to `installer` for the setup EXE or `portable` for the portable ZIP. The selected artifact expires after one day.
- Distribution: obtain Apple Developer ID/notarization and Windows Authenticode signing, validate Gatekeeper/SmartScreen behavior, review bundled notices and scan bundled runtimes. The current preview is ad-hoc/unsigned and not a signed public release. No signing credentials were supplied.
- Migration: import a trusted encrypted Docker backup with its keys; verify balances and history in standalone before retiring the old installation. Keep a separate protected recovery copy.

These gates are tracked in ROADMAP.md. The consumer installer experience remains a preview until native Windows validation and distribution signing are complete.

## Repeatable package tests

Run `python3 scripts/test-mac-package.py --app /path/to/Tyfi.app --stress` on Mac. It relocates the actual package to a new path containing spaces and non-ASCII characters, uses bundled Java/PostgreSQL, creates synthetic households only, runs recovery/load/crash checks and repeats native rendering/shutdown three times. A Java 25 compiler is a developer-only prerequisite. Results and logs remain in an ignored isolated fixture directory.

On Windows, run `scripts/test-windows-stress.ps1 -PackageDirectory /path/to/extracted/Tyfi`, then `scripts/test-windows.ps1 -PackageDirectory /path/to/extracted/Tyfi`. The manual workflow extracts the actual ZIP and invokes these same checks. The stress workload creates up to 50,000 records, sends 1,600 mixed/burst requests, repeats stable-ID writes concurrently, exports the full ledger, restores an encrypted backup, forces backend/database interruption and verifies eight restart/shutdown cycles. This is a bounded workload, not a long-running soak test. Native Windows results must be recorded after execution in Windows; matching shared JAR hashes cannot establish Windows shell/runtime behavior.

`scripts/audit-packages.py RELEASE_DIRECTORY MOUNTED_DMG_DIRECTORY` checks matched Mac and Windows packages built from the same shared application payload, including archive hashes, manifests, shared frontend and JAR content, and packaged Windows dependencies. See [the recorded test results](DESKTOP_TEST_RESULTS.md).

Measured results and the concurrency/lifecycle fixes are documented in [DESKTOP_TEST_RESULTS.md](DESKTOP_TEST_RESULTS.md).
