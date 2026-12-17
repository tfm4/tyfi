import { useId, useState, type FormEvent } from "react";
import { api, type Account } from "./api";
import "./ledger-editor.css";

export function ImportTools({
  accounts,
  onChanged,
}: {
  accounts: Account[];
  onChanged: () => Promise<void>;
}) {
  const helpId = useId();
  const [accountId, setAccountId] = useState("");
  const [custom, setCustom] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const available = accounts.filter((a) => !a.archived);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy || !available.some((a) => a.id === accountId)) return;
    const form = event.currentTarget;
    const values = new FormData(form);
    const file = values.get("file");
    if (!(file instanceof File) || !file.size) {
      setError("Choose a nonempty CSV file.");
      return;
    }
    const body = new FormData();
    body.append("file", file);
    if (custom) {
      const dateColumn = String(values.get("dateColumn") ?? "").trim();
      const balanceColumn = String(values.get("balanceColumn") ?? "").trim();
      const currencyColumn = String(values.get("currencyColumn") ?? "").trim();
      if (
        !dateColumn ||
        !balanceColumn ||
        dateColumn===balanceColumn ||
        (currencyColumn!==''&&[dateColumn,balanceColumn].includes(currencyColumn))
      ) {
        setError("Provide distinct date and balance headers; the optional currency header must also differ.");
        return;
      }
      body.append(
        "mapping",
        JSON.stringify({
          dateColumn,
          balanceColumn,
          currencyColumn,
          dateFormat: values.get("dateFormat"),
          delimiter: values.get("delimiter"),
          decimalFormat: values.get("decimalFormat"),
        }),
      );
    }
    setBusy(true);
    setError("");
    setNotice("");
    let imported = false;
    try {
      await api(
        `/ledger/accounts/${encodeURIComponent(accountId)}/balances/import`,
        { method: "POST", body },
      );
      imported = true;
      setNotice("Balance CSV imported.");
      const input = form.elements.namedItem("file");
      if (input instanceof HTMLInputElement) input.value = "";
      await onChanged();
    } catch (e) {
      setError(
        `${imported ? "Import succeeded, but refreshing failed. " : ""}${e instanceof Error ? e.message : "Could not import CSV."}`,
      );
    } finally {
      setBusy(false);
    }
  }
  return (
    <section className="card import-tools" aria-label="CSV balance import">
      <h2>Import balance history</h2>
      <p id={helpId} className="subtle">
        Import dated native balance observations from a CSV file. Default
        headers: date,balance,currency, with ISO dates (YYYY-MM-DD) and a comma
        delimiter.
      </p>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      {notice && <p role="status">{notice}</p>}
      <form onSubmit={submit} aria-describedby={helpId}>
        <fieldset disabled={busy}>
          <legend>Balance CSV</legend>
          <label>
            Account
            <select
              required
              value={accountId}
              onChange={(e) => setAccountId(e.target.value)}
            >
              <option value="">Choose account</option>
              {available.map((a) => (
                <option key={a.id} value={a.id}>
                  {a.name} · {a.currency}
                </option>
              ))}
            </select>
          </label>
          {!available.length && (
            <p>Create an active account before importing balances.</p>
          )}
          <label>
            CSV file
            <input name="file" type="file" accept=".csv,text/csv" required />
          </label>
          <label className="import-tools-toggle">
            <input
              type="checkbox"
              checked={custom}
              onChange={(e) => setCustom(e.target.checked)}
            />
            Custom bank CSV mapping
          </label>
          {custom && (
            <fieldset>
              <legend>Bank CSV column mapping</legend>
              <p className="subtle">
                Enter the exact column headers from your bank’s balance CSV.
              </p>
              <label>
                Date column
                <input name="dateColumn" defaultValue="date" required />
              </label>
              <label>
                Balance column
                <input name="balanceColumn" defaultValue="balance" required />
              </label>
              <label>
                Currency column (optional; blank uses account currency)
                <input name="currencyColumn" defaultValue="currency" />
              </label>
              <label>
                Date format
                <select name="dateFormat" defaultValue="ISO">
                  <option value="ISO">ISO · YYYY-MM-DD</option>
                  <option value="US">US · MM/DD/YYYY</option>
                </select>
              </label>
              <label>
                Balance number format
                <select name="decimalFormat">
                  <option value="DOT">1,234.56</option>
                </select>
              </label>
              <label>
                Delimiter
                <select name="delimiter" defaultValue=",">
                  <option value=",">Comma (,)</option>
                  <option value=";">Semicolon (;)</option>
                </select>
              </label>
            </fieldset>
          )}
          <button
            className="button button-primary"
            disabled={busy || !available.some((a) => a.id === accountId)}
          >
            {busy ? "Importing…" : "Import balances"}
          </button>
        </fieldset>
      </form>
    </section>
  );
}
