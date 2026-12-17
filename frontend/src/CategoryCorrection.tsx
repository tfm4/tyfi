import { useEffect, useId, useRef, useState, type FormEvent } from "react";
import { api, type Transaction } from "./api";
import { money } from "./money";
import { Button } from "./components/ui/button";
import "./category-correction.css";

export function CategoryCorrection({
  transaction,
  initialCategory,
  categories,
  onClose,
  onSaved,
}: {
  transaction: Transaction;
  initialCategory: string;
  categories: { id: string; name: string }[];
  onClose: () => void;
  onSaved: (ruleSaved: boolean) => Promise<void>;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const title = useId();
  const [category, setCategory] = useState(initialCategory);
  const [makeRule, setMakeRule] = useState(false);
  const [match, setMatch] = useState(
    transaction.description.trim().slice(0, 200),
  );
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => {
    const element = dialog.current;
    element?.showModal();
    return () => element?.close();
  }, []);
  async function save(event: FormEvent) {
    event.preventDefault();
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      await api(`/transactions/${transaction.id}/category`, {
        method: "PUT",
        body: JSON.stringify({
          category,
          rule: makeRule ? { containsText: match.trim() } : null,
        }),
      });
      await onSaved(makeRule);
    } catch (failure) {
      setError(
        failure instanceof Error
          ? failure.message
          : "The category could not be saved.",
      );
    } finally {
      setBusy(false);
    }
  }
  return (
    <dialog
      ref={dialog}
      className="category-correction"
      aria-labelledby={title}
      onCancel={(event) => {
        event.preventDefault();
        if (!busy) onClose();
      }}
    >
      <h2 id={title}>Correct category</h2>
      <p>
        <strong>{transaction.description}</strong>
        <br />
        {transaction.account} · {transaction.booked_on} ·{" "}
        {money(transaction.amount, transaction.currency)}
      </p>
      <form onSubmit={(event) => void save(event)}>
        <fieldset disabled={busy}>
          <label>
            New category
            <select
              value={category}
              onChange={(event) => setCategory(event.target.value)}
              autoFocus
              required
            >
              {categories.map((item) => (
                <option key={item.id} value={item.id}>
                  {item.name}
                </option>
              ))}
            </select>
          </label>
          <label className="category-rule-toggle">
            <input
              type="checkbox"
              checked={makeRule}
              onChange={(event) => setMakeRule(event.target.checked)}
            />
            Also save a merchant rule
          </label>
          {makeRule && (
            <div className="category-rule-details">
              <label>
                Description contains
                <input
                  value={match}
                  onChange={(event) => setMatch(event.target.value)}
                  minLength={2}
                  maxLength={200}
                  required
                  autoComplete="off"
                />
              </label>
              <p>
                Descriptions containing{" "}
                <strong>{match.trim() || "your matching text"}</strong> will use{" "}
                <strong>
                  {categories.find((item) => item.id === category)?.name ??
                    category}
                </strong>{" "}
                on future imports and syncs. Matching ignores case.
              </p>
              <p>
                This creates or updates a rule with priority for matching
                descriptions. Other saved transactions are not changed now, and
                manual category choices always win. Manage rules in Data &amp;
                reports.
              </p>
            </div>
          )}
          {transaction.has_splits && (
            <p>
              This transaction has splits. Split categories still control its
              budget and report totals; use Edit transaction to change those.
            </p>
          )}
          <p>Your correction is kept when this transaction syncs again.</p>
          {error && (
            <p className="error" role="alert">
              {error}
            </p>
          )}
          <div className="category-correction-actions">
            <Button type="submit" disabled={busy}>
              {makeRule ? "Save category and rule" : "Save category"}
            </Button>
            <Button
              type="button"
              variant="outline"
              onClick={onClose}
              disabled={busy}
            >
              Cancel
            </Button>
          </div>
        </fieldset>
      </form>
    </dialog>
  );
}
