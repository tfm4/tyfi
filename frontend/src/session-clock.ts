export type SessionClock = { expiresAt: number; serverDeadline: number };
let clock: SessionClock | null = null;
const listeners = new Set<() => void>();
export function sessionSnapshot() {
  return clock;
}
export function subscribeSession(listener: () => void) {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}
export function clearSessionClock() {
  clock = null;
  listeners.forEach((listener) => listener());
}
export function observeSession(response: Response, requestedAt = Date.now()) {
  const expires = Number(response.headers.get("X-Tyfi-Session-Expires-At"));
  const now = Number(response.headers.get("X-Tyfi-Server-Time"));
  if (
    !Number.isFinite(expires) ||
    !Number.isFinite(now) ||
    expires <= 0 ||
    now <= 0
  )
    return;
  // Concurrent responses may arrive out of order. A shorter old deadline cannot undo activity.
  if (clock && expires < clock.serverDeadline) return;
  clock = {
    expiresAt:
      Date.now() +
      Math.max(0, expires - now - Math.max(0, Date.now() - requestedAt)),
    serverDeadline: expires,
  };
  listeners.forEach((listener) => listener());
}
export function remainingSeconds(value: SessionClock | null, now = Date.now()) {
  return value ? Math.max(0, Math.ceil((value.expiresAt - now) / 1000)) : null;
}
