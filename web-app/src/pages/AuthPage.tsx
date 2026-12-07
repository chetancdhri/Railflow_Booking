import { useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { ApiError, auth, post } from "../lib/api";
import type { TokenResponse } from "../lib/types";

export function AuthPage({ mode }: { mode: "login" | "register" }) {
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const [form, setForm] = useState({ email: "", password: "", fullName: "", phone: "" });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = (k: keyof typeof form) => (e: React.ChangeEvent<HTMLInputElement>) => setForm({ ...form, [k]: e.target.value });

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const body = mode === "login" ? { email: form.email, password: form.password }
        : { email: form.email, password: form.password, fullName: form.fullName, phone: form.phone || null };
      auth.set(await post<TokenResponse>(`/api/auth/${mode}`, body));
      navigate(params.get("next") ?? "/", { replace: true });
    } catch (err) {
      const ae = err as ApiError;
      setError(ae.code === "ACCOUNT_LOCKED" ? "Too many failed attempts. Your account is locked for 15 minutes."
        : ae.fieldErrors ? Object.entries(ae.fieldErrors).map(([k, v]) => `${k}: ${v}`).join(" · ") : ae.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="narrow auth">
      <form className="panel" onSubmit={submit}>
        <h2>{mode === "login" ? "Welcome back" : "Create your account"}</h2>
        {mode === "register" && (
          <div className="field"><label htmlFor="n">Full name</label><input id="n" required value={form.fullName} onChange={set("fullName")} autoComplete="name" /></div>
        )}
        <div className="field"><label htmlFor="e">Email</label><input id="e" type="email" required value={form.email} onChange={set("email")} autoComplete="email" /></div>
        <div className="field">
          <label htmlFor="p">Password</label>
          <input id="p" type="password" required minLength={8} value={form.password} onChange={set("password")} autoComplete={mode === "login" ? "current-password" : "new-password"} />
          {mode === "register" && <small className="muted">At least 8 characters, with letters and numbers.</small>}
        </div>
        {mode === "register" && (
          <div className="field"><label htmlFor="ph">Mobile (optional)</label><input id="ph" value={form.phone} onChange={set("phone")} autoComplete="tel" /></div>
        )}
        {error && <div className="alert error" role="alert">{error}</div>}
        <button className="btn primary big" disabled={busy}>{busy ? "Please wait…" : mode === "login" ? "Log in" : "Sign up"}</button>
        <p className="muted small center">
          {mode === "login" ? <>New here? <Link to={`/register${location.search}`}>Create an account</Link></>
            : <>Already registered? <Link to={`/login${location.search}`}>Log in</Link></>}
        </p>
      </form>
    </div>
  );
}
