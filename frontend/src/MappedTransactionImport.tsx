import { useState, type FormEvent } from "react";
import { api, type Account } from "./api";
import { Button } from "./components/ui/button";
export function MappedTransactionImport({
  accounts,
  onChanged,
}: {
  accounts: Account[];
  onChanged: () => Promise<void>;
}) {
  const [busy, setBusy] = useState(false),
    [error, setError] = useState(""),
    [notice, setNotice] = useState("");
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget,
      data = new FormData(form),
      account = String(data.get("accountId"));
    const mapping = Object.fromEntries(
      [...data.entries()].filter(
        ([key]) => !["file", "accountId"].includes(key),
      ),
    );
    const body = new FormData();
    body.set("file", data.get("file") as File);
    body.set(
      "mapping",
      JSON.stringify({ ...mapping, invertAmounts: data.has("invertAmounts") }),
    );
    setBusy(true);
    setError("");
    setNotice("");
    try {
      await api(
        `/ledger/accounts/${encodeURIComponent(account)}/transactions/import`,
        { method: "POST", body },
      );
      setNotice("Mapped transaction CSV processed.");
      await onChanged();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <section
      className="card import-tools"
      aria-label="Bank transaction CSV import"
    >
      <details>
        <summary>Import transactions from a bank-specific CSV</summary>
        <p className="tiny">
          Map your bank’s column headers and number format. Stable transaction
          IDs are required. For mixed income, expenses and refunds, map a kind
          column or import separate files with the appropriate default kind.
        </p>
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        {notice && <p role="status">{notice}</p>}
        <form onSubmit={submit}>
          <fieldset disabled={busy}>
            <label>
              Mapped transaction account
              <select name="accountId" required>
                <option value="">Choose account</option>
                {accounts
                  .filter((a) => !a.archived)
                  .map((a) => (
                    <option key={a.id} value={a.id}>
                      {a.name} · {a.currency}
                    </option>
                  ))}
              </select>
            </label>
            <label>
              Mapped transaction CSV file
              <input name="file" type="file" accept=".csv,text/csv" required />
            </label>
            <div className="ledger-filters">
              {[
                {
                  key: "idColumn",
                  name: "Stable ID column",
                  value: "external_id",
                },
                {
                  key: "dateColumn",
                  name: "Transaction date column",
                  value: "date",
                },
                {
                  key: "descriptionColumn",
                  name: "Description column",
                  value: "description",
                },
                { key: "amountColumn", name: "Amount column", value: "amount" },
                {
                  key: "currencyColumn",
                  name: "Currency column (blank uses account currency)",
                  value: "",
                },
                {
                  key: "kindColumn",
                  name: "Kind column (optional)",
                  value: "",
                },
                {
                  key: "categoryColumn",
                  name: "Category column (optional)",
                  value: "",
                },
              ].map((f) => (
                <label key={f.key}>
                  {f.name}
                  <input
                    name={f.key}
                    defaultValue={f.value}
                    required={[
                      "idColumn",
                      "dateColumn",
                      "descriptionColumn",
                      "amountColumn",
                    ].includes(f.key)}
                  />
                </label>
              ))}
              <label>
                Default transaction kind
                <select name="defaultKind">
                  <option value="EXPENSE">Expense/refund</option>
                  <option value="INCOME">Income</option>
                </select>
              </label>
              <label>
                Transaction date format
                <select name="dateFormat">
                  <option value="ISO">YYYY-MM-DD</option>
                  <option value="US">MM/DD/YYYY</option>
                </select>
              </label>
              <label>
                Transaction delimiter
                <select name="delimiter">
                  <option value=",">Comma</option>
                  <option value=";">Semicolon</option>
                </select>
              </label>
              <label>
                Transaction number format
                <select name="decimalFormat">
                  <option value="DOT">1,234.56</option>
                </select>
              </label>
            </div>
            <label className="checkbox-label">
              <input type="checkbox" name="invertAmounts" /> Reverse amount
              signs (for banks exporting purchases as positive)
            </label>
            <Button disabled={busy || !accounts.length}>
              {busy ? "Importing…" : "Import mapped transactions"}
            </Button>
          </fieldset>
        </form>
      </details>
    </section>
  );
}
