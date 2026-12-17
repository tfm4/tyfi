import { useCallback, useEffect, useRef, useState } from "react";
import { ExternalLink, Link2, RefreshCw, ShieldCheck } from "lucide-react";
import { api, type Connection } from "./api";
import { Button } from "./components/ui/button";

type SyncState = {
  phase: string;
  lastSuccessAt: string | null;
  retryAt: string | null;
  message: string | null;
};
type Link = {
  id: string;
  state: string;
  url: string | null;
  expiresAt: string;
  connectionId: string | null;
  errorCode?: string | null;
  message?: string | null;
  sync?: SyncState | null;
};

export function PlaidConnections({
  connections,
  refresh,
  onChanged,
  onManualSetup,
}: {
  connections: Connection[];
  refresh: number;
  onChanged: () => Promise<void>;
  onManualSetup: () => void;
}) {
  const [configured, setConfigured] = useState<boolean>();
  const [link, setLink] = useState<Link>();
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const [disconnecting, setDisconnecting] = useState<Connection>();
  const confirmation = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    if (disconnecting) confirmation.current?.showModal();
    else confirmation.current?.close();
  }, [disconnecting]);
  const [watching, setWatching] = useState<string>();
  const checking = useRef(false);
  const changed = useRef(onChanged);
  changed.current = onChanged;

  useEffect(() => {
    let active = true;
    Promise.all([
      api<{ configured: boolean }>("/plaid/status", { background: true }),
      api<Link | undefined>("/plaid/link", { background: true }),
    ])
      .then(([status, pending]) => {
        if (active) {
          setConfigured(status.configured);
          setLink(pending);
        }
      })
      .catch((failure: Error) => {
        if (active) setError(failure.message);
      });
    return () => {
      active = false;
    };
  }, [refresh]);

  async function run(work: () => Promise<void>) {
    if (busy) return;
    setBusy(true);
    setError("");
    setMessage("");
    try {
      await work();
    } catch (failure) {
      setError(
        failure instanceof Error
          ? failure.message
          : "The connection could not be completed.",
      );
    } finally {
      setBusy(false);
    }
  }
  function start(reconnect?: string) {
    void run(async () => {
      setLink(
        await api<Link>("/plaid/link", {
          method: "POST",
          body: JSON.stringify({ reconnect }),
        }),
      );
    });
  }
  const check = useCallback(async (id: string, background = false) => {
    if (checking.current) return;
    checking.current = true;
    setBusy(true);
    setError("");
    try {
      const next = await api<Link>(`/plaid/link/${id}/check`, {
        method: "POST",
        background,
      });
      setLink(next);
      if (next.errorCode) {
        setMessage("");
        return;
      }
      if (next.state === "CONNECTED" && next.connectionId) {
        await changed.current();
        if (next.sync?.phase === "SYNCED") {
          setMessage(
            "Connected. Your accounts and latest available data have been refreshed.",
          );
          setWatching(undefined);
        } else {
          setWatching(next.connectionId);
          setMessage(
            next.sync?.phase === "RETRY_SCHEDULED"
              ? "Connected. The first sync will retry automatically; Plaid may still be preparing data."
              : "Connected. Fetching your accounts and transactions…",
          );
        }
      } else if (next.state === "EXPIRED")
        setMessage("This link expired. Start a new connection.");
      else
        setMessage(
          "Waiting for authorization in your browser. Tyfi checks automatically when you return.",
        );
    } catch (failure) {
      setError(
        failure instanceof Error
          ? failure.message
          : "The connection could not be checked.",
      );
    } finally {
      checking.current = false;
      setBusy(false);
    }
  }, []);
  const pending = link?.state === "WAITING" || link?.state === "CREATING";
  useEffect(() => {
    if (!pending || !link?.id) return;
    const id = link.id;
    let active = true;
    let timer: ReturnType<typeof setTimeout>;
    const poll = async () => {
      if (!active) return;
      if (document.visibilityState === "visible" && document.hasFocus())
        await check(id, true);
      if (active && !link.errorCode)
        timer = setTimeout(() => void poll(), 7000);
    };
    const resume = () => {
      clearTimeout(timer);
      void poll();
    };
    window.addEventListener("focus", resume);
    document.addEventListener("visibilitychange", resume);
    timer = setTimeout(() => void poll(), 1500);
    return () => {
      active = false;
      clearTimeout(timer);
      window.removeEventListener("focus", resume);
      document.removeEventListener("visibilitychange", resume);
    };
  }, [pending, link?.id, link?.errorCode, check]);
  useEffect(() => {
    if (!watching) return;
    let active = true;
    let timer: ReturnType<typeof setTimeout>;
    const poll = async () => {
      if (!active) return;
      try {
        if (document.visibilityState === "visible" && document.hasFocus()) {
          const state = await api<SyncState>(
            `/plaid/connections/${watching}/sync-state`,
            { background: true },
          );
          if (!active) return;
          if (state.phase === "SYNCED") {
            await changed.current();
            setMessage(
              "Connected. Your accounts and latest available data have been refreshed.",
            );
            setWatching(undefined);
            return;
          }
          if (
            [
              "REAUTH_REQUIRED",
              "PAUSED",
              "DISCONNECTING",
              "DISCONNECTED",
            ].includes(state.phase)
          ) {
            setError(state.message ?? "This connection needs attention.");
            setWatching(undefined);
            return;
          }
          setMessage(
            state.phase === "RETRY_SCHEDULED"
              ? `Connected. Synchronization will retry automatically${state.retryAt ? " at " + new Date(state.retryAt).toLocaleTimeString() : ""}.`
              : "Connected. Fetching your accounts and transactions…",
          );
        }
      } catch (failure) {
        if (active)
          setError(
            failure instanceof Error
              ? failure.message
              : "Cannot check synchronization.",
          );
      }
      if (active) timer = setTimeout(() => void poll(), 5000);
    };
    void poll();
    const resume = () => {
      clearTimeout(timer);
      void poll();
    };
    window.addEventListener("focus", resume);
    return () => {
      active = false;
      clearTimeout(timer);
      window.removeEventListener("focus", resume);
    };
  }, [watching]);
  return (
    <section className="card plaid-connect">
      <div className="section-top">
        <div>
          <h2>
            <ShieldCheck size={19} /> Connect through Plaid
          </h2>
          <p className="subtle">
            Authorize in your browser. Tyfi keeps your records on this
            computer.
          </p>
        </div>
      </div>
      {configured === false ? (
        <div>
          <p>
            Plaid credentials are not configured on this computer. CSV and
            manual entry are available.
          </p>
          <Button variant="outline" onClick={onManualSetup}>
            Import a statement CSV
          </Button>
          <p className="subtle">
            Have your own approved Plaid production project? On Mac, choose
            Tyfi → Configure My Plaid Access… in the menu bar. Each household
            supplies its own credentials; Tyfi does not include shared
            developer keys. Provider charges and bank access depend on your
            project.
          </p>
        </div>
      ) : configured ? (
        <>
          <p>
            Connect a bank or card to import USD balances and transactions.
            Plaid charges may apply under your developer plan. Bank passwords
            are entered only in Plaid or your bank’s page.
          </p>
          <p className="subtle">
            Balances come from Plaid’s cached observations, rather than a paid
            live refresh. If no bank update time is provided, the observation
            time is when Tyfi retrieved it. History depends on the
            institution; the initial request asks for up to two years.
          </p>
          {pending ? (
            <div className="plaid-pending" role="status">
              {link.errorCode && (
                <p className="error" role="alert">
                  <strong>{link.errorCode}</strong>: {link.message}
                </p>
              )}
              <p>
                Finish authorizing in your browser, then return to Tyfi. Your
                connection and data refresh automatically.
              </p>
              <div className="button-row">
                {link.url && (
                  <a
                    className="plaid-browser-link"
                    href={link.url}
                    target="_blank"
                    rel="noreferrer"
                    referrerPolicy="no-referrer"
                  >
                    <ExternalLink size={16} /> Continue in browser
                  </a>
                )}
                <Button disabled={busy} onClick={() => void check(link.id)}>
                  <RefreshCw size={15} /> Check connection
                </Button>
                <Button
                  variant="outline"
                  disabled={busy}
                  onClick={() =>
                    void run(async () => {
                      await api(`/plaid/link/${link.id}`, { method: "DELETE" });
                      setLink(undefined);
                    })
                  }
                >
                  Cancel linking
                </Button>
              </div>
              <small>
                Link expires {new Date(link.expiresAt).toLocaleString()}. An
                interrupted session can be resumed here.
              </small>
            </div>
          ) : (
            <Button disabled={busy} onClick={() => start()}>
              <Link2 size={16} /> Connect an institution
            </Button>
          )}
          {!pending &&
            connections
              .filter(
                (c) => c.provider === "plaid" && c.status === "REAUTH_REQUIRED",
              )
              .map((c) => (
                <p key={c.id}>
                  <Button
                    variant="outline"
                    disabled={busy}
                    onClick={() => start(c.id)}
                  >
                    Reauthorize {c.label}
                  </Button>
                </p>
              ))}
          <p className="subtle">
            Availability varies by institution and account type. Credit-card
            access can differ from brokerage access. If yours is unavailable,
            use CSV or manual entry. Link each institution once to avoid
            counting balances twice.
          </p>
        </>
      ) : (
        <p>Checking local Plaid configuration…</p>
      )}
      {connections
        .filter((c) => c.provider === "plaid")
        .map((c) => (
          <div className="plaid-disconnect" key={c.id}>
            <strong>{c.label}</strong>
            {c.status === "DISCONNECTED" ? (
              <p className="subtle">
                Disconnected. Provider access was revoked; accounts, last
                balances and history remain saved. Balances will become stale.
                Re-linking a revoked institution is currently blocked to prevent
                duplicate accounts; use manual/CSV records for now.
              </p>
            ) : c.status === "DISCONNECTING" ? (
              <p className="subtle">
                Disconnection pending. Sync is stopped; revocation is not yet
                confirmed. Tyfi retries while open. {c.last_error}
              </p>
            ) : null}
            {c.status !== "DISCONNECTED" && (
              <Button
                variant="outline"
                size="sm"
                disabled={
                  busy ||
                  (c.status === "DISCONNECTING" &&
                    new Date(c.next_run_at) > new Date())
                }
                onClick={() => setDisconnecting(c)}
              >
                {c.status === "DISCONNECTING"
                  ? "Retry disconnection"
                  : `Disconnect ${c.label}`}
              </Button>
            )}
          </div>
        ))}
      {disconnecting && (
        <dialog
          ref={confirmation}
          role="alertdialog"
          aria-label="Confirm bank disconnection"
          className="disconnect-confirm"
          onCancel={(event) => {
            event.preventDefault();
            if (!busy) setDisconnecting(undefined);
          }}
        >
          <h3>Disconnect {disconnecting.label}?</h3>
          <p>
            This revokes Plaid access for every account at this connection and
            stops updates. Stored transactions, balances and net-worth inclusion
            stay unchanged. You can archive accounts separately if needed.
            Re-linking after revocation currently requires further
            account-identity support; Tyfi blocks a duplicate connection.
          </p>
          <div className="button-row">
            <Button
              disabled={busy}
              onClick={() =>
                void run(async () => {
                  const state = await api<SyncState>(
                    `/plaid/connections/${disconnecting.id}/disconnect`,
                    {
                      method: "POST",
                      body: JSON.stringify({ confirmation: "DISCONNECT" }),
                    },
                  );
                  setDisconnecting(undefined);
                  await changed.current();
                  setMessage(
                    state.phase === "DISCONNECTED"
                      ? "Disconnected. Provider access revoked; your saved history is retained."
                      : "Sync stopped. Provider revocation is pending and will retry while Tyfi is open.",
                  );
                })
              }
            >
              Confirm disconnect
            </Button>
            <Button
              variant="outline"
              disabled={busy}
              onClick={() => setDisconnecting(undefined)}
            >
              Keep connection
            </Button>
          </div>
        </dialog>
      )}
      <details className="connection-verification">
        <summary>Verify your imported data</summary>
        <ol>
          <li>
            Compare each account’s reported balance and observation date with
            your bank. Cards and loans show amounts owed; they reduce net worth.
          </li>
          <li>
            Compare a completed statement period in Transactions. Check
            purchases, refunds and pending-to-posted changes; initial history
            may arrive in stages.
          </li>
          <li>
            Review transfer and duplicate suggestions in Transactions. Confirm
            only matches you recognize. Card payments should not count as new
            spending.
          </li>
          <li>
            Correct categories and splits where needed. A ledger total is not a
            replacement for a bank-reported balance.
          </li>
        </ol>
      </details>
      {message && <p role="status">{message}</p>}
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
    </section>
  );
}
