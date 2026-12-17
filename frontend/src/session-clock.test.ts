import { afterEach, expect, it, vi } from "vitest";
import {
  clearSessionClock,
  observeSession,
  remainingSeconds,
  sessionSnapshot,
} from "./session-clock";
afterEach(() => {
  clearSessionClock();
  vi.useRealTimers();
});
function response(now: number, deadline: number) {
  return new Response(null, {
    headers: {
      "X-Tyfi-Server-Time": String(now),
      "X-Tyfi-Session-Expires-At": String(deadline),
    },
  });
}
it("uses server duration despite local clock skew and subtracts long request time", () => {
  vi.useFakeTimers();
  vi.setSystemTime(50000000);
  observeSession(response(1000000, 2800000), Date.now() - 90000);
  expect(remainingSeconds(sessionSnapshot())).toBe(1710);
  vi.advanceTimersByTime(1709500);
  expect(remainingSeconds(sessionSnapshot())).toBe(1);
  vi.advanceTimersByTime(500);
  expect(remainingSeconds(sessionSnapshot())).toBe(0);
});
it("rejects missing headers and stale concurrent responses; accepts renewal", () => {
  observeSession(new Response());
  expect(sessionSnapshot()).toBeNull();
  observeSession(response(1000000, 2800000));
  const current = sessionSnapshot();
  observeSession(response(900000, 2700000));
  expect(sessionSnapshot()).toBe(current);
  observeSession(response(1100000, 2900000));
  expect(sessionSnapshot()?.serverDeadline).toBe(2900000);
});
