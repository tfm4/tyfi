import { useEffect, useState, type FormEvent } from "react";
import { api } from "./api";
import { money } from "./money";
import { Button } from "./components/ui/button";
type Category = { id: string; name: string };
type Transfer = {
  id: string;
  left_account: string;
  right_account: string;
  left_description: string;
  right_description: string;
  amount: string;
  currency: string;
};
type Duplicate = {
  id: string;
  left_id: string;
  right_id: string;
  description: string;
  amount: string;
  currency: string;
  left_source: string;
  right_source: string;
};
type Rule = { id: string; contains_text: string; category_id: string };
export function Review({
  categories,
  refresh,
  changed,
}: {
  categories: Category[];
  refresh: number;
  changed: () => Promise<void>;
}) {
  const [rules, setRules] = useState<Rule[]>([]),
    [transfers, setTransfers] = useState<Transfer[]>([]),
    [duplicates, setDuplicates] = useState<Duplicate[]>([]),
    [error, setError] = useState(""),
    [busy, setBusy] = useState(false);
  async function load() {
    try {
      const [r, t, d] = await Promise.all([
        api<Rule[]>("/rules"),
        api<Transfer[]>("/transfers"),
        api<Duplicate[]>("/duplicates"),
      ]);
      setRules(r);
      setTransfers(t);
      setDuplicates(d);
    } catch (e) {
      setError((e as Error).message);
    }
  }
  useEffect(() => {
    void load();
  }, [refresh]);
  async function act(work: () => Promise<unknown>) {
    setBusy(true);
    setError("");
    try {
      await work();
      await load();
      await changed();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  function addRule(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = e.currentTarget;
    const data = new FormData(form);
    void act(async () => {
      await api("/rules", {
        method: "POST",
        body: JSON.stringify({
          containsText: data.get("containsText"),
          category: data.get("category"),
          priority: 100,
        }),
      });
      form.reset();
    });
  }
  return (
    <section className="card review-card">
      <h2>Ledger housekeeping</h2>
      <p className="subtle">
        Review matches before they change your reports. Equal amounts alone are
        never proof.
      </p>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      <div className="report-grid">
        <div>
          <h3>Transfer suggestions · {transfers.length}</h3>
          {transfers.length ? (
            transfers.map((t) => (
              <div className="review-row" key={t.id}>
                <strong>
                  {t.left_account} ↔ {t.right_account}
                </strong>
                <small>
                  {t.left_description} · {t.right_description}
                </small>
                <span>{money(t.amount, t.currency)}</span>
                <Button
                  size="sm"
                  variant="outline"
                  disabled={busy}
                  onClick={() =>
                    void act(() =>
                      api(`/transfers/${t.id}/confirm`, { method: "POST" }),
                    )
                  }
                >
                  Confirm transfer
                </Button>
              </div>
            ))
          ) : (
            <p className="tiny">No transfers need review.</p>
          )}
          <h3>Possible duplicate records · {duplicates.length}</h3>
          {duplicates.map((d) => (
            <div className="review-row" key={d.id}>
              <strong>
                {d.description} · {money(d.amount, d.currency)}
              </strong>
              <small>
                Choose the source to keep in reports. Both raw records remain
                stored.
              </small>
              <div className="account-actions">
                {[
                  { id: d.left_id, source: d.left_source },
                  { id: d.right_id, source: d.right_source },
                ].map((t) => (
                  <Button
                    size="sm"
                    variant="outline"
                    key={t.id}
                    disabled={busy}
                    onClick={() =>
                      void act(() =>
                        api(`/duplicates/${d.id}/confirm`, {
                          method: "POST",
                          body: JSON.stringify({ keepId: t.id }),
                        }),
                      )
                    }
                  >
                    Keep {t.source}
                  </Button>
                ))}
              </div>
            </div>
          ))}
          {!duplicates.length && (
            <p className="tiny">No duplicate records need review.</p>
          )}
        </div>
        <div>
          <h3>Categorization rules</h3>
          {rules.map((r) => (
            <div className="review-row" key={r.id}>
              <span>
                “{r.contains_text}” → {r.category_id}
              </span>
              <Button
                size="sm"
                variant="ghost"
                disabled={busy}
                onClick={() =>
                  void act(() => api(`/rules/${r.id}`, { method: "DELETE" }))
                }
              >
                Remove rule
              </Button>
            </div>
          ))}
          <form onSubmit={addRule}>
            <label>
              Merchant description contains
              <input name="containsText" required maxLength={200} />
            </label>
            <label>
              Assign category
              <select name="category">
                {categories.map((c) => (
                  <option key={c.id} value={c.id}>
                    {c.name}
                  </option>
                ))}
              </select>
            </label>
            <Button disabled={busy} size="sm">
              Add rule
            </Button>
          </form>
          <p className="tiny">
            Rules apply to future imports and sync updates. Manual categories
            take priority.
          </p>
        </div>
      </div>
    </section>
  );
}
