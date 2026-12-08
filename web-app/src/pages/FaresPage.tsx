import { useState } from "react";
import { Link } from "react-router-dom";
import { liveError, LiveMeta } from "../components/LiveMeta";
import { StationInput } from "../components/StationInput";
import { api, ApiError, CLASS_NAMES, inr } from "../lib/api";
import type { LiveData, RcAvailability, RcFareSearch, RcUnreservedFare, Station } from "../lib/types";

const tomorrow = () => new Date(Date.now() + 86400000).toISOString().slice(0, 10);
const CLASSES = ["1A", "2A", "3A", "3E", "CC", "EC", "SL", "2S"];
const STATUS_BADGE: Record<string, string> = { AVAILABLE: "badge-ok", RAC: "badge-rac", WAITLIST: "badge-wl", REGRET: "badge-bad", NOT_AVAILABLE: "badge-bad" };

/** Fares on a route (every train, every class), live seat availability, and unreserved (UTS) fares. */
export function FaresPage() {
  const [tab, setTab] = useState<"route" | "seats" | "uts">("route");
  const [from, setFrom] = useState<Station | null>(null);
  const [to, setTo] = useState<Station | null>(null);
  const [day, setDay] = useState(tomorrow());
  const [quota, setQuota] = useState("GN");
  const [train, setTrain] = useState("");
  const [cls, setCls] = useState("3A");
  const [fares, setFares] = useState<LiveData<RcFareSearch> | null>(null);
  const [seats, setSeats] = useState<LiveData<RcAvailability> | null>(null);
  const [uts, setUts] = useState<LiveData<RcUnreservedFare> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const run = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!from || !to) return setError("Pick both stations from the list.");
    if (from.code === to.code) return setError("Origin and destination must differ.");
    if (tab === "seats" && !/^[0-9A-Za-z]{4,6}$/.test(train.trim())) return setError("Enter the train number (4–6 characters).");
    setBusy(true); setError(null);
    const q = `from=${from.code}&to=${to.code}`;
    try {
      if (tab === "route") setFares(await api(`/api/rail/fares?${q}&date=${day}&quota=${quota}`));
      if (tab === "seats") setSeats(await api(`/api/rail/trains/${encodeURIComponent(train.trim().toUpperCase())}/seats?${q}&date=${day}&class=${cls}&quota=${quota}`));
      if (tab === "uts") setUts(await api(`/api/rail/fares/unreserved?${q}`));
    } catch (err) {
      const a = err as ApiError;
      setError(liveError(a.code, a.message));
    } finally {
      setBusy(false);
    }
  };

  const classesInResult = fares ? Array.from(new Set(fares.data.trains.flatMap((t) => t.fares.map((f) => f.class_code))))
    .sort((a, b) => CLASSES.indexOf(a) - CLASSES.indexOf(b)) : [];

  return (
    <div className="narrow wide">
      <div className="page-head">
        <div>
          <span className="eyebrow">Plan</span>
          <h1>Fares & availability</h1>
          <p>Compare fares across every train on a route, check live seats for one train, or price an unreserved ticket.</p>
        </div>
      </div>
      <div className="tabs" role="tablist">
        <button type="button" role="tab" aria-selected={tab === "route"} className={tab === "route" ? "active" : ""} onClick={() => { setTab("route"); setError(null); }}>Compare fares</button>
        <button type="button" role="tab" aria-selected={tab === "seats"} className={tab === "seats" ? "active" : ""} onClick={() => { setTab("seats"); setError(null); }}>Seat availability</button>
        <button type="button" role="tab" aria-selected={tab === "uts"} className={tab === "uts" ? "active" : ""} onClick={() => { setTab("uts"); setError(null); }}>Unreserved fare</button>
      </div>
      <form className="panel" onSubmit={run}>
        <div className="form-grid">
          <StationInput label="From" value={from} onChange={setFrom} />
          <StationInput label="To" value={to} onChange={setTo} />
          {tab !== "uts" && (
            <div className="field"><label htmlFor="fd">Date</label>
              <input id="fd" type="date" value={day} min={new Date().toISOString().slice(0, 10)} onChange={(e) => setDay(e.target.value)} /></div>
          )}
          {tab === "seats" && (
            <>
              <div className="field"><label htmlFor="ft">Train number</label><input id="ft" value={train} maxLength={6} onChange={(e) => setTrain(e.target.value)} placeholder="e.g. 12952" /></div>
              <div className="field"><label htmlFor="fc">Class</label>
                <select id="fc" value={cls} onChange={(e) => setCls(e.target.value)}>{CLASSES.map((c) => <option key={c} value={c}>{c} · {CLASS_NAMES[c]}</option>)}</select></div>
            </>
          )}
          {tab !== "uts" && (
            <div className="field"><label htmlFor="fq">Quota</label>
              <select id="fq" value={quota} onChange={(e) => setQuota(e.target.value)}><option value="GN">General</option><option value="TQ">Tatkal</option></select></div>
          )}
          <button className="btn primary" disabled={busy}>{busy ? "Checking…" : tab === "route" ? "Compare fares" : tab === "seats" ? "Check seats" : "Get fare"}</button>
        </div>
      </form>
      {error && <div className="alert error" role="alert">{error}</div>}

      {tab === "route" && fares && (
        <section className="panel">
          <h2>{fares.data.from_station_code} → {fares.data.to_station_code} · {fares.data.journey_date}</h2>
          {fares.data.trains.length === 0 ? <div className="empty"><strong>No fares for this route</strong>Try another date.</div> : (
            <div className="table-wrap">
              <table className="table">
                <thead><tr><th>Train</th>{classesInResult.map((c) => <th key={c}>{c}</th>)}</tr></thead>
                <tbody>
                  {fares.data.trains.map((t) => (
                    <tr key={t.train_number}>
                      <td><Link to={`/trains/${t.train_number}`}><b>{t.train_number}</b></Link></td>
                      {classesInResult.map((c) => <td key={c}>{inr(t.fares.find((f) => f.class_code === c)?.fare)}</td>)}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <LiveMeta d={fares} />
        </section>
      )}

      {tab === "seats" && seats && (
        <section className="panel">
          <h2>Train {seats.data.train_number} · {seats.data.journey_date} · {seats.data.quota}</h2>
          <div className="classes">
            {(seats.data.classes ?? []).map((c) => (
              <div key={c.class_code} className="class-tile static">
                <span className="cls">{c.class_code}<small>{CLASS_NAMES[c.class_code] ?? ""}</small></span>
                <span className="fare">{inr(c.total_fare ?? c.fare ?? undefined)}</span>
                <span className={`badge ${STATUS_BADGE[c.status] ?? "badge-loading"}`}>{c.availability_text ?? c.status}</span>
              </div>
            ))}
          </div>
          <LiveMeta d={seats} />
        </section>
      )}

      {tab === "uts" && uts && (
        <section className="panel">
          <h2>{uts.data.from_station_code} → {uts.data.to_station_code} · unreserved, one adult</h2>
          {(uts.data.routes ?? []).length === 0 ? <p className="muted">No unreserved fare found.</p> : (
            <table className="table"><thead><tr><th>Route</th><th>Fare</th></tr></thead>
              <tbody>{uts.data.routes!.map((r) => <tr key={r.route}><td>{r.route}</td><td><b>{inr(r.fare)}</b></td></tr>)}</tbody></table>
          )}
          <LiveMeta d={uts} />
        </section>
      )}
    </div>
  );
}
