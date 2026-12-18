# Tyfi standalone preview 0.5.4

Tyfi keeps one household on this computer. Java, PostgreSQL and the app are bundled; you do not need Docker or developer tools. Each friend's installation starts independently with no demo accounts, transactions, balances or developer credentials.

## First use

1. On Apple Silicon Macs with macOS 13 or later, copy Tyfi.app to Applications and open it. On Windows x64, run the setup executable or extract the full portable ZIP and open Tyfi.exe from the extracted Tyfi folder. Choose a Windows program path with ASCII characters. Spaces are supported. Both are development previews with distribution signing pending.
2. Choose a household password: 14 or more characters, at most 72 UTF-8 bytes. Your username is `household`. Choose a workspace preset; Settings can change visible features later.
3. Add accounts in Accounts. Enter bank-reported assets as signed balances and credit cards/loans as nonnegative amounts owed. Cards and debts reduce net worth. Manual/CSV use needs no provider account or subscription.
4. Import a bank statement in Data & reports, or enter transactions manually. Keep stable transaction IDs for repeat CSV imports. Importing transactions does not calculate or replace a reported account balance. Use Transactions → Uncategorized to classify records; category changes can optionally create a merchant rule for later imports.
5. Review Bills suggestions. Suggestions are uncertain, not confirmed subscriptions. Only recent candidates appear by default. Dismiss incorrect suggestions or mark confirmed charges ended; full history remains available. Missing payments can mean delayed imports rather than cancellation.

### Try a sample import and backup

Use a disposable Tyfi household for this walkthrough, for example in a separate operating system user account.

1. In **Accounts → Add account**, enter **Sample checking** as the account name and **Sample Bank** as the financial institution. Choose **CHECKING**, enter `$1,000.00` as the **Current balance**, and click **Save record**.
2. Save the following as `tyfi-sample.csv`. In **Data & reports → Import transactions**, choose **Sample checking**, select the file, and click **Import CSV**.

   ```csv
   external_id,date,description,amount,currency,kind,category
   sample-grocery-1,2026-11-01,Sample grocery purchase,-42.38,USD,EXPENSE,groceries
   sample-refund-1,2026-11-02,Sample grocery refund,5.00,USD,REFUND,groceries
   ```

3. In **Transactions**, verify that the purchase and refund appear once each. Import the same file again and check that there are still two entries. In **Accounts**, verify that **Sample checking** still shows the recorded balance of `$1,000.00`.
4. Choose **Tyfi → Back Up Now**, then **Tyfi → Show Data and Backups**. Confirm that a new `.tfb` file appears in the `backups` folder. To test recovery, follow the [restore steps below](#recovery-and-updates) in a disposable household and verify the same account balance and two transactions after signing back in.

## Optional bank linking

Use your own approved Plaid production project. Do not copy another household's client ID/secret. On Mac, choose Tyfi → Configure My Plaid Access… and enter your production client ID and secret. Saving privately restarts local services and signs you out. Setup validates the local credential format; project approval, bank support and charges are checked separately when linking. Credentials are stored in an owner-only file outside the application, never included in a release or exposed to the app's browser UI. Existing installations with protected `plaid_client_id` / `plaid_secret` files remain supported.

Sign in, open Connections, and authorize through the external Plaid/bank browser page. Returning to Tyfi automatically checks completion and refreshes the latest available data. History can arrive in stages and balances can be cached. Tyfi does not purchase a paid live-balance refresh. Bank passwords belong only in Plaid or your bank's page. Linking is US/USD bank/card data; investment ingestion and Apple Card's iPhone companion are not implemented. TSP's observed unsupported MFA remains unresolved. CSV/manual entry is the fallback when an institution or authentication method is unavailable.

Connections includes Disconnect with an explicit confirmation. It stops updates, revokes the Plaid Item, and retains accounts, balances, inclusion settings and transaction history. Failed revocation stays visibly pending and retries with backoff while Tyfi is open; it is not reported as completed. A provider may still display OAuth permission in its own manager after Plaid removes an Item. Re-linking a revoked institution is currently blocked to prevent duplicate accounts; explicit account-identity reconciliation remains a future step. Reauthorization of an existing expired connection is supported. Changing production credentials requires disconnecting existing Items and canceling pending enrollment first.

## Verify real data

Compare reported balances and observation dates with your bank, then compare a completed statement period against Transactions. Review refunds, card payments/transfers, pending-to-posted changes and duplicate suggestions. Confirm only matches you recognize. Compare the same dates and currency; never make a ledger total stand in for a bank-reported balance. Connections contains this review guide. Automated tests do not certify your bank's returned data or its completeness.

## Recovery and updates

Tyfi → Back Up Now creates an encrypted `.tfb` database backup. Automatic backups and scheduled sync run while Tyfi is open. Use Tyfi → Show Data and Backups to find the data directory. On Mac it is `~/Library/Application Support/Tyfi`. On Windows it is `%LOCALAPPDATA%\Tyfi`. Tyfi opens existing data in the previous preview's data folder when the new folder is absent. Use the menu to see the active location. Keep the backup and its `secrets/backup_key` and `secrets/token_key` in separate protected locations. The backup key is required to restore the encrypted file. The token key and the original Plaid project credentials are needed to resume existing provider connections on another computer.

Restore or Import Encrypted Backup… asks for a trusted `.tfb` or older `.hfb` file and its original keys. It authenticates the file before database work and saves a pre-restore backup. After a successful restore, sign in with the household login from the backup. If the restored database fails migration or startup, Tyfi recovers the prior database and key. The current limit is 256 MiB. Test recovery in a disposable household before relying on it. Reset Household Password… sets a new local password and revokes sessions.

For updates, quit Tyfi, replace only the application, then reopen it. Household data lives outside the app. Quitting stops only Tyfi-owned local services. Removing application files does not delete household records. Keep recovery material before updates or migrations. Importing a trusted encrypted backup from the old Docker installation leaves that original database intact. Never run two instances against the same data directory.

## Platform and distribution status

The interface is dark-only and offers USD. Exact dollar text entry accepts `$1,234.56`. Settings supports dragging dashboard widgets. Hiding features changes presentation only; it does not delete records, stop synchronization or change net worth.

The Windows preview stores records in `%LOCALAPPDATA%/Tyfi`, bundles WebView2's offline installer, and preserves household data when uninstalling program files. Check the [desktop test results](../../docs/DESKTOP_TEST_RESULTS.md) for available platform evidence and the [packaging guide](../../docs/PACKAGING.md) for signing status. Keep household data and keys outside shared archives.
