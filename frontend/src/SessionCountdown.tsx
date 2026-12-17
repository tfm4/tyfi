import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { Clock3 } from "lucide-react";
import { api } from "./api";
import {
  remainingSeconds,
  sessionSnapshot,
  subscribeSession,
} from "./session-clock";
import { Button } from "./components/ui/button";

export function SessionCountdown() {
  const clock = useSyncExternalStore(
    subscribeSession,
    sessionSnapshot,
    sessionSnapshot,
  );
  const [now, setNow] = useState(Date.now());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const expired = useRef(false);
  const seconds = remainingSeconds(clock, now);
  useEffect(() => {
    const tick = () => setNow(Date.now());
    const timer = setInterval(tick, 1000);
    window.addEventListener("focus", tick);
    document.addEventListener("visibilitychange", tick);
    return () => {
      clearInterval(timer);
      window.removeEventListener("focus", tick);
      document.removeEventListener("visibilitychange", tick);
    };
  }, []);
  useEffect(() => {
    if (seconds === 0 && !expired.current) {
      expired.current = true;
      window.dispatchEvent(new Event("tyfi-session-expired"));
      // Do not revive or extend a session after the locally observed deadline.
    }
  }, [seconds]);
  if (seconds === null) return null;
  const warning = seconds <= 120;
  const text = `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
  return (
    <div className={`session-countdown${warning ? " session-warning" : ""}`}>
      <span
        title="Time until automatic sign out. Background refresh does not extend your session."
        aria-label={`Session expires in ${Math.floor(seconds / 60)} minutes ${seconds % 60} seconds`}
      >
        <Clock3 size={15} /> {warning ? "Signing out in" : "Session"}{" "}
        <span className="session-time">{text}</span>
      </span>
      {warning && (
        <Button
          variant="outline"
          disabled={busy}
          onClick={() => {
            setBusy(true);
            setError("");
            void api("/session/extend", { method: "POST" })
              .catch((failure: Error) => setError(failure.message))
              .finally(() => {
                setBusy(false);
                setNow(Date.now());
              });
          }}
        >
          Stay signed in
        </Button>
      )}
      {warning && (
        <span className="sr-only" role="status">
          Your session is about to end. Choose Stay signed in to continue.
        </span>
      )}
      {error && <span role="alert">{error}</span>}
    </div>
  );
}
