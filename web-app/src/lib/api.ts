import type { ApiErrorBody, TokenResponse, User } from "./types";

/**
 * Tiny fetch wrapper.
 * - The access token (15 min) lives only in memory; the rotating refresh token in localStorage.
 * - On a 401 it refreshes ONCE and retries. Concurrent 401s share a single in-flight refresh, because refresh
 *   tokens are single-use: two parallel refreshes would look like token theft and revoke the whole session.
 */
export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string, public fieldErrors?: Record<string, string>) {
    super(message);
  }
}

const REFRESH_KEY = "railflow.refresh";
const USER_KEY = "railflow.user";
let accessToken: string | null = null;
let refreshing: Promise<boolean> | null = null;
const listeners = new Set<(u: User | null) => void>();

export const auth = {
  user(): User | null {
    const raw = localStorage.getItem(USER_KEY);
    return raw ? (JSON.parse(raw) as User) : null;
  },
  accessToken: () => accessToken,
  onChange(fn: (u: User | null) => void) {
    listeners.add(fn);
    return () => listeners.delete(fn);
  },
  set(t: TokenResponse) {
    accessToken = t.accessToken;
    localStorage.setItem(REFRESH_KEY, t.refreshToken);
    localStorage.setItem(USER_KEY, JSON.stringify(t.user));
    listeners.forEach((l) => l(t.user));
  },
  clear() {
    accessToken = null;
    localStorage.removeItem(REFRESH_KEY);
    localStorage.removeItem(USER_KEY);
    listeners.forEach((l) => l(null));
  },
  async logout() {
    const rt = localStorage.getItem(REFRESH_KEY);
    auth.clear();
    if (rt) await fetch("/api/auth/logout", { method: "POST", headers: json, body: JSON.stringify({ refreshToken: rt }) });
  },
};

const json = { "Content-Type": "application/json" };

async function refresh(): Promise<boolean> {
  const rt = localStorage.getItem(REFRESH_KEY);
  if (!rt) return false;
  refreshing ??= (async () => {
    try {
      const res = await fetch("/api/auth/refresh", { method: "POST", headers: json, body: JSON.stringify({ refreshToken: rt }) });
      if (!res.ok) {
        auth.clear();
        return false;
      }
      auth.set(await res.json());
      return true;
    } finally {
      setTimeout(() => (refreshing = null), 0);
    }
  })();
  return refreshing;
}

export async function api<T>(path: string, init: RequestInit & { idempotencyKey?: string } = {}, retried = false): Promise<T> {
  if (!accessToken && !retried && localStorage.getItem(REFRESH_KEY)) await refresh();
  const headers: Record<string, string> = { ...json, ...(init.headers as Record<string, string>) };
  if (accessToken) headers.Authorization = `Bearer ${accessToken}`;
  if (init.idempotencyKey) headers["Idempotency-Key"] = init.idempotencyKey;
  const res = await fetch(path, { ...init, headers });
  if (res.status === 401 && !retried && (await refresh())) return api<T>(path, init, true);
  if (!res.ok) {
    let body: Partial<ApiErrorBody> = {};
    try {
      body = await res.json();
    } catch {
      /* non-JSON error */
    }
    throw new ApiError(res.status, body.code ?? String(res.status), body.message ?? res.statusText, body.fieldErrors);
  }
  if (res.status === 204) return undefined as T;
  return res.json() as Promise<T>;
}

/** GET that also returns one response header (search reports the state of the live timetable in X-Live-Data). */
export async function getWithHeader<T>(path: string, header: string): Promise<{ body: T; header: string | null }> {
  const res = await fetch(path, { headers: accessToken ? { Authorization: `Bearer ${accessToken}` } : {} });
  if (!res.ok) {
    let b: Partial<ApiErrorBody> = {};
    try { b = await res.json(); } catch { /* non-JSON */ }
    throw new ApiError(res.status, b.code ?? String(res.status), b.message ?? res.statusText);
  }
  return { body: (await res.json()) as T, header: res.headers.get(header) };
}

/** "as of 10:42" / "3 min ago" for live data. */
export const ago = (iso: string) => {
  const min = Math.round((Date.now() - new Date(iso).getTime()) / 60000);
  return min < 1 ? "just now" : min < 60 ? `${min} min ago` : `at ${istTime(iso)} IST`;
};

export const post = <T>(path: string, body?: unknown, extra: { idempotencyKey?: string } = {}) =>
  api<T>(path, { method: "POST", body: body === undefined ? undefined : JSON.stringify(body), ...extra });

export const inr = (n: number | undefined) =>
  n === undefined || n === null ? "—" : `₹${Number(n).toLocaleString("en-IN", { maximumFractionDigits: 2 })}`;
export const time = (iso: string) => new Date(iso).toLocaleTimeString("en-IN", { hour: "2-digit", minute: "2-digit", hour12: false });
/** Wall-clock time in India for timestamps that carry an offset (live data): railway times are always IST. */
export const istTime = (iso: string) =>
  new Date(iso).toLocaleTimeString("en-IN", { hour: "2-digit", minute: "2-digit", hour12: false, timeZone: "Asia/Kolkata" });
export const date = (iso: string) => new Date(iso).toLocaleDateString("en-IN", { weekday: "short", day: "numeric", month: "short" });
export const duration = (min: number) => `${Math.floor(min / 60)}h ${String(min % 60).padStart(2, "0")}m`;
export const CLASS_NAMES: Record<string, string> = {
  SL: "Sleeper", AC3: "AC 3 Tier", AC2: "AC 2 Tier", AC1: "AC First Class", CC: "AC Chair Car",
};
