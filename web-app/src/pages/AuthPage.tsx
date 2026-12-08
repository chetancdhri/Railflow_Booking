import { useEffect, useMemo, useRef, useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { useAuth } from "../components/useAuth";
import { ApiError, auth, post } from "../lib/api";
import type { TokenResponse } from "../lib/types";

type Mode = "login" | "register";
type Form = { email: string; password: string; fullName: string; phone: string };
type Errors = Partial<Record<keyof Form, string>>;

/** Only same-site paths are allowed as a post-login destination (no "//evil.example" or absolute URLs). */
export function safeNext(next: string | null): string {
  return next && next.startsWith("/") && !next.startsWith("//") && !next.startsWith("/\\") ? next : "/";
}

const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const PHONE = /^\+?[0-9]{10,15}$/;

function validate(mode: Mode, f: Form): Errors {
  const e: Errors = {};
  if (!EMAIL.test(f.email.trim())) e.email = "Enter a valid email address";
  if (mode === "login") {
    if (!f.password) e.password = "Enter your password";
    return e;
  }
  if (!f.fullName.trim()) e.fullName = "Enter your name as on your ID";
  if (f.password.length < 8) e.password = "Use at least 8 characters";
  else if (!/[A-Za-z]/.test(f.password) || !/\d/.test(f.password)) e.password = "Use both letters and numbers";
  else if (f.password.length > 72) e.password = "Use at most 72 characters";
  const phone = f.phone.replace(/[\s-]/g, "");
  if (phone && !PHONE.test(phone)) e.phone = "10–15 digits, optionally starting with +";
  return e;
}

function strength(p: string): number {
  if (!p) return 0;
  let s = 0;
  if (p.length >= 8) s++;
  if (/[A-Za-z]/.test(p) && /\d/.test(p)) s++;
  if (p.length >= 12) s++;
  if (/[^A-Za-z0-9]/.test(p) && /[a-z]/.test(p) && /[A-Z]/.test(p)) s++;
  return Math.max(1, s);
}

const SERVER_FIELDS: Record<string, keyof Form> = { email: "email", password: "password", fullName: "fullName", phone: "phone" };

export function AuthPage({ mode }: { mode: Mode }) {
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const user = useAuth();
  const next = safeNext(params.get("next"));
  const [form, setForm] = useState<Form>({ email: "", password: "", fullName: "", phone: "" });
  const [touched, setTouched] = useState<Partial<Record<keyof Form, boolean>>>({});
  const [serverErrors, setServerErrors] = useState<Errors>({});
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [show, setShow] = useState(false);
  const [submitted, setSubmitted] = useState(false);
  const firstField = useRef<HTMLInputElement>(null);

  // Already signed in: the sign-in page has nothing to do.
  useEffect(() => {
    if (user) navigate(next, { replace: true });
  }, [user, next, navigate]);

  // Switching between sign in and sign up starts clean.
  useEffect(() => {
    setTouched({}); setServerErrors({}); setError(null); setSubmitted(false);
    firstField.current?.focus();
  }, [mode]);

  const errors = useMemo(() => ({ ...validate(mode, form), ...serverErrors }), [mode, form, serverErrors]);
  const show_ = (k: keyof Form) => (submitted || touched[k]) && errors[k];
  const set = (k: keyof Form) => (e: React.ChangeEvent<HTMLInputElement>) => {
    setForm({ ...form, [k]: e.target.value });
    if (serverErrors[k]) setServerErrors({ ...serverErrors, [k]: undefined });
  };
  const blur = (k: keyof Form) => () => setTouched({ ...touched, [k]: true });

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setSubmitted(true);
    setError(null);
    const local = validate(mode, form);
    if (Object.keys(local).length) {
      document.getElementById(`f-${Object.keys(local)[0]}`)?.focus();
      return;
    }
    setBusy(true);
    try {
      const email = form.email.trim().toLowerCase();
      const body = mode === "login" ? { email, password: form.password }
        : { email, password: form.password, fullName: form.fullName.trim(), phone: form.phone.replace(/[\s-]/g, "") || null };
      auth.set(await post<TokenResponse>(`/api/auth/${mode}`, body));
      navigate(next, { replace: true });
    } catch (err) {
      const ae = err as ApiError;
      if (ae.fieldErrors) {
        const mapped: Errors = {};
        Object.entries(ae.fieldErrors).forEach(([k, v]) => { if (SERVER_FIELDS[k]) mapped[SERVER_FIELDS[k]] = v; });
        setServerErrors(mapped);
      }
      setError(messageFor(ae, mode));
      if (ae.code === "INVALID_CREDENTIALS") {
        // Clear the password for the retry without flagging the now-empty field as a mistake.
        setForm((f) => ({ ...f, password: "" }));
        setSubmitted(false);
        setTouched((t) => ({ ...t, password: false }));
        document.getElementById("f-password")?.focus();
      }
    } finally {
      setBusy(false);
    }
  };

  const s = strength(form.password);
  const other = mode === "login" ? "/register" : "/login";
  const qs = params.get("next") ? `?next=${encodeURIComponent(next)}` : "";

  return (
    <div className="auth-shell">
      <aside className="auth-aside" aria-hidden>
        <span className="eyebrow" style={{ color: "#ffc266" }}>RailFlow</span>
        <h2>Indian Railways journeys, booked in minutes.</h2>
        <ul>
          <li><span className="tick">✓</span><span><b>Every real train</b>Real timetables, live running status and station boards across India.</span></li>
          <li><span className="tick">✓</span><span><b>Seats you can trust</b>Held for 10 minutes while you pay, never double-booked.</span></li>
          <li><span className="tick">✓</span><span><b>RAC & waitlist upgrades</b>Moved up automatically when someone cancels.</span></li>
          <li><span className="tick">✓</span><span><b>Instant refunds</b>Cancel online; refunds follow the published policy.</span></li>
        </ul>
      </aside>

      <section className="auth-main">
        <form className="auth-card" onSubmit={submit} noValidate aria-labelledby="auth-title">
          <h1 id="auth-title">{mode === "login" ? "Sign in" : "Create your account"}</h1>
          <p className="sub">{mode === "login" ? "Welcome back. Sign in to book and manage your trips." : "It takes a minute. You can book right after."}</p>

          {error && <div className="alert error" role="alert">{error}</div>}

          {mode === "register" && (
            <div className="field">
              <label htmlFor="f-fullName">Full name</label>
              <input id="f-fullName" ref={firstField} value={form.fullName} onChange={set("fullName")} onBlur={blur("fullName")}
                autoComplete="name" aria-invalid={!!show_("fullName")} aria-describedby="e-fullName" />
              {show_("fullName") && <span id="e-fullName" className="error-text">{errors.fullName}</span>}
            </div>
          )}

          <div className="field">
            <label htmlFor="f-email">Email</label>
            <input id="f-email" ref={mode === "login" ? firstField : undefined} type="email" inputMode="email" value={form.email}
              onChange={set("email")} onBlur={blur("email")} autoComplete={mode === "login" ? "username" : "email"}
              aria-invalid={!!show_("email")} aria-describedby="e-email" placeholder="you@example.com" />
            {show_("email") && <span id="e-email" className="error-text">{errors.email}</span>}
          </div>

          <div className="field">
            <label htmlFor="f-password">Password</label>
            <div className="input-group">
              <input id="f-password" type={show ? "text" : "password"} value={form.password} onChange={set("password")} onBlur={blur("password")}
                autoComplete={mode === "login" ? "current-password" : "new-password"} aria-invalid={!!show_("password")}
                aria-describedby="e-password h-password" />
              <button type="button" className="reveal" onClick={() => setShow(!show)} aria-pressed={show}
                aria-label={show ? "Hide password" : "Show password"}>{show ? "Hide" : "Show"}</button>
            </div>
            {mode === "register" && form.password && (
              <div className={`strength s${s}`} aria-hidden><i /><i /><i /><i /></div>
            )}
            {show_("password") ? <span id="e-password" className="error-text">{errors.password}</span>
              : mode === "register" && <span id="h-password" className="hint">At least 8 characters, with letters and numbers.</span>}
          </div>

          {mode === "register" && (
            <div className="field">
              <label htmlFor="f-phone">Mobile number <span className="muted">(optional)</span></label>
              <input id="f-phone" type="tel" inputMode="tel" value={form.phone} onChange={set("phone")} onBlur={blur("phone")}
                autoComplete="tel" placeholder="+91 98765 43210" aria-invalid={!!show_("phone")} aria-describedby="e-phone" />
              {show_("phone") ? <span id="e-phone" className="error-text">{errors.phone}</span>
                : <span className="hint">For journey alerts. We never share it.</span>}
            </div>
          )}

          <button className="btn primary big" disabled={busy}>
            {busy && <span className="spinner" aria-hidden />}
            {busy ? (mode === "login" ? "Signing in…" : "Creating account…") : mode === "login" ? "Sign in" : "Create account"}
          </button>

          <p className="switch">
            {mode === "login" ? <>New to RailFlow? <Link to={`${other}${qs}`}>Create an account</Link></>
              : <>Already have an account? <Link to={`${other}${qs}`}>Sign in</Link></>}
          </p>
          {mode === "login" && (
            <div className="demo">Trying the demo? Create an account in a few seconds. Payments on this site are simulated.</div>
          )}
        </form>
      </section>
    </div>
  );
}

function messageFor(e: ApiError, mode: Mode): string {
  switch (e.code) {
    case "INVALID_CREDENTIALS": return "That email and password don't match. Check them and try again.";
    case "ACCOUNT_LOCKED": return "Too many failed attempts. For your security the account is locked for 15 minutes.";
    case "EMAIL_TAKEN": return "An account with this email already exists. Sign in instead.";
    case "VALIDATION_FAILED": case "VALIDATION_ERROR": return "Please fix the highlighted fields.";
    case "RATE_LIMITED": case "429": return "Too many attempts. Please wait a minute and try again.";
  }
  if (e.status >= 500 || e.status === 0) return "We couldn't reach the server. Please try again in a moment.";
  return e.message || (mode === "login" ? "Sign in failed." : "Sign up failed.");
}
