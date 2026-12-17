import { useEffect, useId, useRef, useState, type FormEvent } from "react";
import Decimal from "decimal.js";
import { api, type Transaction } from "./api";
import "./ledger-editor.css";

const Exact = Decimal.clone({ precision: 64 });
const kinds = ["EXPENSE", "INCOME", "TRANSFER", "REFUND"] as const;
type Split = { amount: string; category: string; kind: string };
type Details = {
  id: string;
  notes: string | null;
  tags: string[];
  splits: Split[];
  reimbursementOf: string | null;
  transferWith: string | null;
};
type Props = {
  transaction: Transaction;
  categories: { id: string; name: string }[];
  transactions: Transaction[];
  onClose: () => void;
  onSaved: () => Promise<void>;
};

// Native ledger amounts have at most sixteen integer and eight fractional digits.
function amount(value: string): Decimal | null {
  if (!/^-?\d{1,16}(?:\.\d{1,8})?$/.test(value)) return null;
  return new Exact(value);
}
function label(t: Transaction) {
  return `${t.booked_on} · ${t.account} · ${t.description} · ${t.amount} ${t.currency}`;
}

export function LedgerEditor(props: Props) {
  // Reset all draft and request state if the parent selects a different record.
  return <Editor key={props.transaction.id} {...props} />;
}

function Editor({
  transaction,
  categories,
  transactions,
  onClose,
  onSaved,
}: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  const sumId = useId();
  const fieldId = useId();
  const [loaded, setLoaded] = useState(false);
  const [notes, setNotes] = useState("");
  const [tags, setTags] = useState("");
  const [splits, setSplits] = useState<Split[]>([]);
  const [reimbursementOf, setReimbursementOf] = useState("");
  const [transferWith, setTransferWith] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const [reload, setReload] = useState(0);
  const parent = amount(transaction.amount);
  const positive = !!parent?.gt(0);
  const originals = transactions.filter(
    (t) =>
      t.id !== transaction.id &&
      amount(t.amount)?.lt(0) &&
      t.kind === "EXPENSE",
  );
  const parsed = splits.map((s) => amount(s.amount));
  const total = parsed.every((v) => v !== null)
    ? parsed.reduce<Decimal>((sum, v) => sum.plus(v!), new Exact(0))
    : null;
  const validSplits =
    splits.length === 0 ||
    (!!parent &&
      !!total &&
      total.eq(parent) &&
      splits.every(
        (s, i) =>
          parsed[i] !== null &&
          !parsed[i]!.isZero() &&
          categories.some((c) => c.id === s.category) &&
          kinds.some((k) => k === s.kind) &&
          (s.kind === "TRANSFER" ||
            (s.kind === "EXPENSE" ? parsed[i]!.lt(0) : parsed[i]!.gt(0))),
      ));
  const validReimbursement =
    !reimbursementOf ||
    (positive && originals.some((t) => t.id === reimbursementOf));
  useEffect(() => {
    const previous = document.activeElement;
    dialog.current?.showModal();
    return () => {
      dialog.current?.close();
      if (previous instanceof HTMLElement) previous.focus();
    };
  }, []);
  useEffect(() => {
    let active = true;
    setLoaded(false);
    setError("");
    void api<Details>(
      `/ledger/transactions/${encodeURIComponent(transaction.id)}`,
    )
      .then((data) => {
        if (!active) return;
        setNotes(data.notes ?? "");
        setTags(data.tags.join(", "));
        setSplits(data.splits);
        setReimbursementOf(data.reimbursementOf ?? "");
        setTransferWith(data.transferWith);
        setLoaded(true);
      })
      .catch((e) => {
        if (active)
          setError(
            e instanceof Error ? e.message : "Could not load transaction.",
          );
      });
    return () => {
      active = false;
    };
  }, [transaction.id, reload]);

  function editSplit(index: number, patch: Partial<Split>) {
    setSplits((rows) =>
      rows.map((row, i) => (i === index ? { ...row, ...patch } : row)),
    );
  }
  async function save(event: FormEvent) {
    event.preventDefault();
    if (!loaded || busy || !validSplits || !validReimbursement) return;
    setBusy(true);
    setError("");
    setNotice("");
    let saved = false;
    try {
      await api(`/ledger/transactions/${encodeURIComponent(transaction.id)}`, {
        method: "PUT",
        body: JSON.stringify({
          notes,
          tags: [
            ...new Set(
              tags
                .split(",")
                .map((t) => t.trim())
                .filter(Boolean),
            ),
          ],
          splits,
          reimbursementOf: reimbursementOf || null,
        }),
      });
      saved = true;
      await onSaved();
      onClose();
    } catch (e) {
      setError(
        `${saved ? "Changes saved, but refreshing failed. " : ""}${e instanceof Error ? e.message : "Could not save transaction."}`,
      );
    } finally {
      setBusy(false);
    }
  }
  return (
    <dialog
      ref={dialog}
      className="ledger-editor"
      aria-labelledby={titleId}
      aria-modal="true"
      role="dialog"
      onCancel={(e) => {
        e.preventDefault();
        onClose();
      }}
    >
      <header className="ledger-editor-header">
        <h2 id={titleId}>Edit transaction</h2>
        <button
          type="button"
          className="button button-ghost"
          onClick={onClose}
          aria-label="Close transaction editor"
        >
          Close
        </button>
      </header>
      <p>{label(transaction)}</p>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      {notice && <p role="status">{notice}</p>}
      {!loaded && (
        <>
          {!error ? (
            <p role="status">Loading transaction…</p>
          ) : (
            <button
              type="button"
              className="button button-outline"
              onClick={() => setReload((n) => n + 1)}
            >
              Retry loading
            </button>
          )}
        </>
      )}
      <form onSubmit={save}>
        <fieldset disabled={!loaded || busy}>
          <legend>Transaction details</legend>
          <label>
            <span id={`${fieldId}-notes`}>Notes</span>
            <textarea
              aria-labelledby={`${fieldId}-notes`}
              value={notes}
              onChange={(e) => setNotes(e.target.value)}
              rows={3}
            />
          </label>
          <label>
            <span id={`${fieldId}-tags`}>Tags (comma-separated)</span>
            <input
              aria-labelledby={`${fieldId}-tags`}
              value={tags}
              onChange={(e) => setTags(e.target.value)}
            />
          </label>
          <h3>Components · {transaction.currency}</h3>
          <p className="subtle">
            Use signed native amounts. Expense is negative; income and refund
            are positive. Removing all components clears the split.
          </p>
          {splits.map((s, index) => (
            <fieldset key={index} className="ledger-split">
              <legend>Component {index + 1}</legend>
              <label>
                <span id={`${fieldId}-amount-${index}`}>
                  Amount ({transaction.currency})
                </span>
                <input
                  aria-labelledby={`${fieldId}-amount-${index}`}
                  required
                  inputMode="decimal"
                  value={s.amount}
                  aria-describedby={sumId}
                  onChange={(e) => editSplit(index, { amount: e.target.value })}
                />
              </label>
              <label>
                <span id={`${fieldId}-category-${index}`}>Category</span>
                <select
                  aria-labelledby={`${fieldId}-category-${index}`}
                  required
                  value={s.category}
                  onChange={(e) =>
                    editSplit(index, { category: e.target.value })
                  }
                >
                  <option value="">Choose category</option>
                  {s.category &&
                    !categories.some((c) => c.id === s.category) && (
                      <option value={s.category}>
                        Unavailable category ({s.category})
                      </option>
                    )}
                  {categories.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name}
                    </option>
                  ))}
                </select>
              </label>
              <label>
                <span id={`${fieldId}-kind-${index}`}>Kind</span>
                <select
                  aria-labelledby={`${fieldId}-kind-${index}`}
                  value={s.kind}
                  onChange={(e) => editSplit(index, { kind: e.target.value })}
                >
                  {!kinds.some((k) => k === s.kind) && (
                    <option value={s.kind}>{s.kind}</option>
                  )}
                  {kinds.map((k) => (
                    <option key={k}>{k}</option>
                  ))}
                </select>
              </label>
              <button
                type="button"
                className="button button-ghost"
                aria-label={`Remove component ${index + 1}`}
                onClick={() =>
                  setSplits((rows) => rows.filter((_, i) => i !== index))
                }
              >
                Remove
              </button>
            </fieldset>
          ))}
          <p id={sumId} role="status">
            {splits.length
              ? `Component sum: ${total?.toFixed() ?? "invalid amount"} ${transaction.currency}; parent: ${transaction.amount} ${transaction.currency}. ${validSplits ? "Components match." : "Amounts must sum exactly, with valid categories and signed kinds."}`
              : "No split components."}
          </p>
          <div className="ledger-editor-actions">
            <button
              type="button"
              className="button button-outline"
              onClick={() =>
                setSplits((rows) => [
                  ...rows,
                  {
                    amount: "",
                    category: categories[0]?.id ?? "",
                    kind: positive ? "INCOME" : "EXPENSE",
                  },
                ])
              }
            >
              Add component
            </button>
            <button
              type="button"
              className="button button-outline"
              disabled={!parent?.lt(0) || !categories.length}
              onClick={() =>
                setSplits([
                  {
                    amount: "",
                    category:
                      transaction.category_id || categories[0]?.id || "",
                    kind: "TRANSFER",
                  },
                  {
                    amount: "",
                    category:
                      transaction.category_id || categories[0]?.id || "",
                    kind: "EXPENSE",
                  },
                ])
              }
            >
              Loan payment preset
            </button>
          </div>
          <p className="subtle">
            Loan preset replaces components with principal (TRANSFER) and
            interest (EXPENSE). Enter both as negative amounts.
          </p>
          <label>
            <span id={`${fieldId}-reimbursement`}>
              Reimbursement of original expense
            </span>
            <select
              aria-labelledby={`${fieldId}-reimbursement`}
              value={reimbursementOf}
              disabled={!positive && !reimbursementOf}
              onChange={(e) => setReimbursementOf(e.target.value)}
            >
              <option value="">No reimbursement link</option>
              {reimbursementOf &&
                !originals.some((t) => t.id === reimbursementOf) && (
                  <option value={reimbursementOf}>
                    Existing link ({reimbursementOf}) — clear or replace
                  </option>
                )}
              {positive &&
                originals.map((t) => (
                  <option key={t.id} value={t.id}>
                    {label(t)}
                  </option>
                ))}
            </select>
          </label>
          <p className="subtle">
            Only positive transactions can reimburse an original negative
            expense.
          </p>
          {!validReimbursement && (
            <p role="alert">
              Clear or replace the unavailable reimbursement link before saving.
            </p>
          )}
          <button
            className="button button-primary"
            disabled={!validSplits || !validReimbursement}
          >
            Save changes
          </button>
        </fieldset>
      </form>
      {transferWith && (
        <p className="subtle">
          The existing transfer link is retained in history.
        </p>
      )}
    </dialog>
  );
}
