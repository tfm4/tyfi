import { afterEach, it, expect, vi } from "vitest";
import { api, refreshCsrf, ApiError } from "./api";
afterEach(() => vi.unstubAllGlobals());
it("accepts a successful creation with no response body", async () => {
  const mock = vi
    .fn()
    .mockResolvedValueOnce(
      new Response(
        JSON.stringify({ token: "test-token", headerName: "X-CSRF-TOKEN" }),
      ),
    )
    .mockResolvedValueOnce(new Response(null, { status: 201 }));
  vi.stubGlobal("fetch", mock);
  await refreshCsrf();
  await expect(
    api("/transactions", { method: "POST", body: "{}" }),
  ).resolves.toBeUndefined();
  expect(new Headers(mock.mock.calls[1][1].headers).get("X-CSRF-TOKEN")).toBe(
    "test-token",
  );
});
it("preserves session failure status for reauthentication", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn().mockResolvedValue(new Response(null, { status: 401 })),
  );
  await expect(api("/accounts")).rejects.toBeInstanceOf(ApiError);
});
