# Desktop test results

## Tyfi rename validation — 2026-12-17

The renamed Tyfi macOS package passed its ad-hoc signature check, standalone recovery, 50,000-transaction stress, and three WebKit launch and shutdown cycles. The recovery driver decrypted and restored an older encrypted backup in a disposable household. A separate disposable Mac home verified that the default launcher opens an existing household in the previous preview's data folder. A synthetic cross-platform check confirmed that the Docker and standalone backup implementations can read each other's new backups.

The source passed 85 backend unit tests, 83 PostgreSQL integration tests, 17 frontend unit tests, the production frontend build, five backup tests, and 11 isolated Chromium tests. npm audit reported zero findings. Trivy reported zero high or critical findings in the packaged Java backend. NuGet reported zero vulnerable packages for the Windows project.

The renamed Windows x64 package passed on Windows Server 2025 x64. The installer rejected unsupported program paths, upgraded a disposable earlier-schema household, removed the previous launcher, and preserved the database and token root key during uninstall. The extracted package passed WebView2, authenticated backup and restore, and the 50,000-transaction concurrency and restart checks.

## App fixes validation — 2026-12-16

The rebuilt macOS 0.5.4 preview passed the ad-hoc signature check, standalone recovery in 55.45 seconds, the 50,000-transaction stress driver in 75.30 seconds, and all three native WebKit start and shutdown cycles. The recovery driver verified that a rejected older-schema restore returned to the prior database, retained its token root key, and left the backend running. The tests used disposable households.

The Mac source checks passed 85 backend unit tests, 83 PostgreSQL integration tests, 17 frontend unit tests and the production frontend build. The PostgreSQL coverage includes the transition from an overpaid Plaid credit card back to an amount owed, with available cash and the earlier frozen snapshot preserved.

All 11 Chromium workflows passed on disposable Mac-hosted databases. The household workflow covered a dashboard-only failure, retrying account and transaction saves after their committed responses were dropped, and the manual amount and category defaults. The planning workflow verified that Refresh view picks up a budget changed outside the screen. The final category fallback change passed both workflows again and the rebuilt package passed recovery and three WebKit start and shutdown cycles.

On Windows 11 Pro ARM64 in VMware Fusion, the same application source passed WebView2 smoke and standalone recovery under x64 emulation. The recovery driver took 537 seconds and included the rejected-restore regression. The test used the preview Windows shell and bundled runtimes with verified hashes, a fresh temporary package, and disposable data.

The full Windows stress driver passed in 569.53 seconds. It completed the 50,000-transaction workload, retained one record after 32 concurrent stable-ID writes, preserved exact totals through encrypted backup and restore, and completed all eight restart and shutdown cycles after crash recovery. The runner reported completion, and the final check found zero test-owned child processes and zero PostgreSQL PID markers.

## Native Windows x64 validation — 2026-12-16

The first hosted native x64 runs failed at PostgreSQL initialization even though the same application worked in the Windows ARM VM. In a separate x64 probe, the packaged PostgreSQL initializer could not read a disposable password file whose ACL was tied to the default Administrators owner. The same initializer succeeded when the protected file and directory named the current user directly. The supervisor now assigns its private Windows files to the current process user and applies an owner-only ACL. PostgreSQL continues to drop its administrator privileges.

With the ownership fix, the extracted x64 ZIP passed WebView2 smoke, standalone recovery, and the complete 50,000-transaction stress driver on Windows Server 2025 x64. Recovery verified the Windows credential ACL, and stress completed all eight restart and shutdown cycles. The Mac package also passed recovery, stress, and all three native WebKit start and shutdown cycles again.

The installer check separately exposed a PostgreSQL initialization error when the program folder contained an accented character. The installer and portable launcher now validate the program path before startup. Windows program directories require ASCII characters. Spaces are supported, and the data-path checks retain a non-ASCII folder. [PostgreSQL bug report](https://www.postgresql.org/message-id/16926-e4ef345545d185ab@postgresql.org)

On 2026-12-17, the updated 0.5.4 installer passed on Windows Server 2025 x64. Setup rejected a non-ASCII program folder before installation. It installed into a path containing spaces, then upgraded a synthetic V16 household to V17. The installed app preserved the login and account balance in a data directory containing an accented character, and the uninstaller removed the application and its registration while preserving the database and token root key. The installed app passed WebView2 smoke after the upgrade.
