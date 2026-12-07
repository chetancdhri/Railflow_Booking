import { useEffect, useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { StationInput } from "../components/StationInput";
import { StatusBadge } from "../components/StatusBadge";
import { api, CLASS_NAMES, date, duration, inr, time } from "../lib/api";
import type { Availability, Station, TrainResult } from "../lib/types";

const today = () => new Date(Date.now() + 86400000).toISOString().slice(0, 10);

export function SearchPage() {
  const [params, setParams] = useSearchParams();
  const navigate = useNavigate();
  const [from, setFrom] = useState<Station | null>(null);
  const [to, setTo] = useState<Station | null>(null);
  const [day, setDay] = useState(params.get("date") ?? today());
  const [results, setResults] = useState<TrainResult[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);

  // Restore a search from the URL (shareable / back-button friendly).
  useEffect(() => {
    const f = params.get("from"), t = params.get("to"), d = params.get("date");
    if (!f || !t || !d) return;
    api<Station[]>(`/api/stations?q=${f}`).then((s) => setFrom(s.find((x) => x.code === f) ?? null));
    api<Station[]>(`/api/stations?q=${t}`).then((s) => setTo(s.find((x) => x.code === t) ?? null));
    setLoading(true);
    setError(null);
    api<TrainResult[]>(`/api/trains/search?from=${f}&to=${t}&date=${d}`)
      .then(setResults)
      .catch((e) => setError(e.message))
      .finally(() => setLoading(false));
  }, [params]);

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!from || !to) return setError("Pick both stations from the list");
    if (from.code === to.code) return setError("Origin and destination must differ");
    setParams({ from: from.code, to: to.code, date: day });
  };

  return (
    <>
      <section className="hero">
        <h1>Where to next?</h1>
        <p>Live seat availability, instant confirmation, automatic waitlist upgrades.</p>
        <form className="search-card" onSubmit={submit}>
          <StationInput label="From" value={from} onChange={setFrom} />
          <button type="button" className="swap" aria-label="Swap stations" onClick={() => { setFrom(to); setTo(from); }}>⇄</button>
          <StationInput label="To" value={to} onChange={setTo} />
          <div className="field">
            <label htmlFor="date">Date</label>
            <input id="date" type="date" value={day} min={new Date().toISOString().slice(0, 10)} onChange={(e) => setDay(e.target.value)} />
          </div>
          <button className="btn primary big" type="submit">Search trains</button>
        </form>
      </section>

      {error && <div className="alert error" role="alert">{error}</div>}
      {loading && <div className="skeleton-list">{[1, 2, 3].map((i) => <div key={i} className="skeleton" />)}</div>}
      {results && !loading && (
        <section className="results">
          <h2>{results.length} train{results.length === 1 ? "" : "s"} · {params.get("from")} → {params.get("to")} · {date(params.get("date")!)}</h2>
          {results.length === 0 && <p className="muted">No direct trains on this date. Try another day.</p>}
          {results.map((r) => <TrainCard key={r.runId} r={r} onPick={(cls) =>
            navigate(`/book/${r.runId}?from=${r.from.code}&to=${r.to.code}&cls=${cls}`)} />)}
        </section>
      )}
      {!results && !loading && (
        <section className="tips">
          <div><strong>Never double-booked</strong><span>Seats are held atomically for 10 minutes while you pay.</span></div>
          <div><strong>RAC & waitlist</strong><span>Full train? Join the queue and get upgraded automatically on cancellations.</span></div>
          <div><strong>Instant refunds</strong><span>Cancel online; refunds follow the published policy.</span></div>
        </section>
      )}
    </>
  );
}

function TrainCard({ r, onPick }: { r: TrainResult; onPick: (cls: string) => void }) {
  const [avail, setAvail] = useState<Availability | null>(null);
  useEffect(() => {
    api<Availability>(`/api/availability/runs/${r.runId}?from=${r.from.code}&to=${r.to.code}`).then(setAvail).catch(() => {});
  }, [r]);
  const cancelled = r.status === "CANCELLED";
  return (
    <article className={`train-card ${cancelled ? "cancelled" : ""}`}>
      <header>
        <div>
          <h3>{r.trainName} <span className="muted">#{r.trainNumber}</span></h3>
          <span className="chip">{r.trainType}</span>
          {r.delayMinutes > 0 && <span className="chip warn">Delayed {r.delayMinutes} min</span>}
          {cancelled && <span className="chip bad">Cancelled</span>}
        </div>
        <Link to={`/book/${r.runId}?from=${r.from.code}&to=${r.to.code}`} className="muted small">Seat map →</Link>
      </header>
      <div className="timeline">
        <div><strong>{time(r.departureTime)}</strong><span>{r.from.code} · {date(r.departureTime)}</span></div>
        <div className="line"><span>{duration(r.durationMinutes)} · {r.distanceKm} km</span></div>
        <div className="right"><strong>{time(r.arrivalTime)}</strong><span>{r.to.code} · {date(r.arrivalTime)}</span></div>
      </div>
      <div className="classes">
        {r.classes.map((c) => {
          const a = avail?.classes.find((x) => x.coachType === c.coachType);
          return (
            <button key={c.coachType} className="class-tile" disabled={cancelled || a?.status === "REGRET"} onClick={() => onPick(c.coachType)}>
              <span className="cls">{c.coachType}<small>{CLASS_NAMES[c.coachType] ?? c.label}</small></span>
              <span className="fare">{inr(c.fare)}</span>
              {a ? <StatusBadge status={a.status} /> : <span className="badge badge-loading">…</span>}
            </button>
          );
        })}
      </div>
    </article>
  );
}
