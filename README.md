# Tyfi

Tyfi is a local-first household finance app for tracking accounts, transactions, budgets, bills, debts, and savings goals. It also includes optional investment records, retirement projections, reports, and cash-flow forecasts. Manual entry and CSV imports work without a provider account. Financial records live on your computer.

## Choose how to run Tyfi

| Platform | Run from source | Standalone desktop preview |
| --- | --- | --- |
| macOS | Docker Desktop and Python 3 | Apple Silicon, macOS 13 or later. The 0.5.4 preview has been tested on macOS and is ad-hoc signed. |
| Windows | Docker Desktop with WSL 2 integration and Python 3 inside WSL | Windows x64 portable ZIP or per-user installer built from source. The preview passed installer, upgrade, uninstall, WebView2, and recovery checks on native Windows Server 2025 x64. |

The standalone app bundles Java and PostgreSQL. On Mac, copy a built `Tyfi.app` to Applications. On Windows, run the setup executable or extract the entire portable ZIP and open `Tyfi.exe` inside the extracted `Tyfi` folder. Use a Windows program path with ASCII characters. Spaces are supported. Choose a password at first launch and sign in as `household`. See the [standalone guide](desktop/standalone/README.md) for first use and backups, and the [packaging guide](docs/PACKAGING.md) to build your own preview. Distribution signing and macOS notarization are pending.

### macOS source setup

Install and start Docker Desktop, then install Python 3 and Git. Open Terminal for the setup commands.

### Windows source setup

1. Install WSL 2 with a Linux distribution. Start Docker Desktop and enable WSL integration for that distribution. [Docker Desktop WSL 2 setup](https://docs.docker.com/desktop/features/wsl/)
2. Open a terminal in that distribution and install Git and Python 3 there. Clone under your Linux home directory so setup can apply Linux file permissions.

### Build and start Tyfi

Run the same commands in Terminal on macOS or in your WSL terminal on Windows:

```sh
cd ~
git clone https://github.com/tfm4/tyfi.git
cd tyfi
python3 scripts/setup.py
docker compose up --build -d --wait
```

Choose a password with at least 14 characters and at most 72 UTF-8 bytes when setup prompts. Open **http://127.0.0.1:8080** in your browser and sign in as `household`. Setup generates the database passwords and encryption keys once. Compose publishes the web UI on loopback and keeps the database and application server on internal container networks.

Use `docker compose stop` to stop Tyfi and `docker compose up -d --wait` to restart it. The named database volume preserves records. If port 8080 is already in use, stop the other local service or choose a separate loopback port.

## Local settings and credentials

- **Compose settings.** `scripts/setup.py` creates an ignored `.env` with the UID and GID needed to read the generated files. Use [`.env.example`](.env.example) to see optional settings. Keep the generated UID/GID entries when editing `.env`.
- **Optional direnv.** If your macOS or WSL shell already has [direnv](https://direnv.net/) enabled, run `direnv allow` after reviewing [`.envrc`](.envrc). It loads the local Compose settings. Docker Compose reads `.env` on its own, so setup also works without direnv.
- **Secrets.** Compose reads the household and database passwords, token key, and backup key from the ignored `secrets/` directory. Standalone Tyfi stores these files in its user data directory. Keep passwords, API keys, and developer tokens out of `.env`, `.envrc`, frontend settings, commits, and release archives.
- **Plaid.** Optional US/USD bank and card syncing currently requires each user to have their own approved Plaid production project. On the Mac standalone preview, choose **Tyfi → Configure My Plaid Access…**. The app writes the credentials to a protected file in its data directory and sends bank consent through the external browser. The default Compose setup does not mount Plaid credentials, and the Windows preview has no equivalent setup menu. [Connection scope and limitations](docs/PHASE5_CONNECTIONS.md)

## First steps

1. Add an account and record the balance reported by your bank. Enter card and loan amounts as positive amounts owed. Debts reduce net worth. New entries use USD. Existing records keep their original currency.
2. Enter transactions manually or import a CSV under **Data & reports**. Outflows are negative and inflows are positive. Keep a stable transaction ID for each CSV row so repeated imports can recognize the same record.

   ```csv
   external_id,date,description,amount,currency,kind,category
   bank-row-0001,2026-11-01,Neighborhood grocery,-42.38,USD,EXPENSE,groceries
   bank-row-0002,2026-11-02,Grocery refund,5.00,USD,REFUND,groceries
   ```

3. Review suggested transfers, possible duplicates, and recurring charges before confirming them. Imported transactions do not change the reported account balance.
4. Open **Settings → Customize Tyfi** to choose a preset or turn on optional modules. [Accounting and module details](docs/ARCHITECTURE.md)

If you are trying the standalone preview, follow the [sample import and backup walkthrough](desktop/standalone/README.md#try-a-sample-import-and-backup) with a disposable household.

## Data and backups

- **Standalone macOS** stores data under `~/Library/Application Support/Tyfi`. **Standalone Windows** uses `%LOCALAPPDATA%\Tyfi`. On upgrade, Tyfi opens the previous preview's data folder if the new folder is absent. Use the app's backup and restore controls. Quit Tyfi before replacing the program files with a new build.
- **Compose** stores records in a named database volume and writes encrypted backups to `backups/`. Run `sh scripts/backup.sh` to create one manually. See [the restore script](scripts/restore.sh) for the replacement command and its requirements.
- Keep a protected copy of the encrypted `.tfb` backup and store its `backup_key` and `token_key` separately. Tyfi also restores older encrypted `.hfb` backups. The backup key is required to restore the encrypted archive. Preserve the token key if restoring provider connections. Test restoration on a disposable household before relying on it. [Recovery notes and known limits](docs/PACKAGING.md)

## Development

Tyfi uses a React/TypeScript frontend, Java 25 with Spring Boot, and PostgreSQL with Flyway. Install Java 25, Maven 3.9+, Node 24+, and Docker for Testcontainers. On Windows, use WSL for the Compose tools and native PowerShell for [desktop packaging and validation](docs/PACKAGING.md).

```sh
mvn -f backend/pom.xml verify
npm --prefix frontend ci
npm --prefix frontend test
npm --prefix frontend run build
```

`mvn test` runs the backend unit tests. `mvn verify` adds integration tests using disposable PostgreSQL containers. For Playwright tests, use a separate checkout with synthetic data and a dedicated Compose project on port 18080. Set it up with `python3 scripts/setup.py --generate-password`, then build and start it with `docker compose -p tyfi-e2e -f compose.yaml -f compose.e2e.yaml up --build -d --wait`. From `frontend/`, run `PLAYWRIGHT_BROWSERS_PATH=../.tools/browsers npx playwright install chromium` and `npm run test:e2e`.

Before publishing source, run `gitleaks git --log-opts='--all --reflog' --redact .` to check Git history. Check uncommitted source with the staged-file procedure in the [Git collaboration guide](docs/GIT_COLLABORATION.md). Keep exports, screenshots, archives, backups, and credentials out of commits.

## Project status

The manual/CSV workflows and core finance modules are implemented. The current Mac preview has private Plaid setup and a disconnect flow. The owner has tested bank onboarding with a subset of institutions. The packaged app has passed recovery and stress checks on macOS, on native Windows x64, and on Windows 11 ARM under x64 emulation. See the [roadmap](docs/ROADMAP.md) for release and distribution status.

## License

Tyfi is source-available under Apache License 2.0 with Commons Clause 1.0. Third-party components retain their own licenses. [License terms](LICENSE)
