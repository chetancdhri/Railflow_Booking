import { useEffect, useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { StationInput } from "../components/StationInput";
import { StatusBadge } from "../components/StatusBadge";
import { useAuth } from "../components/useAuth";
import { api, ApiError, CLASS_NAMES, date, duration, getWithHeader, inr, post, time } from "../lib/api";
import type { Availability, LiveDataState, Station, TrainResult } from "../lib/types";

const LIVE_BADGE: Record<string, string> = { AVAILABLE: "badge-ok", RAC: "badge-rac", WAITLIST: "badge-wl", REGRET: "badge-bad", NOT_AVAILABLE: "badge-bad", TRAIN_CANCELLED: "badge-bad" };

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
  const [liveState, setLiveState] = useState<LiveDataState | null>(null);

  // Restore a search from the URL (shareable / back-button friendly).
  useEffect(() => {
    const f = params.get("from"), t = params.get("to"), d = params.get("date");
    if (!f || !t || !d) return;
    // Only fills the form back in; a failure here must not break the search itself.
    api<Station[]>(`/api/stations?q=${encodeURIComponent(f)}`).then((s) => setFrom(s.find((x) => x.code === f) ?? null)).catch(() => {});
    api<Station[]>(`/api/stations?q=${encodeURIComponent(t)}`).then((s) => setTo(s.find((x) => x.code === t) ?? null)).catch(() => {});
    setLoading(true);
    setError(null);
    getWithHeader<TrainResult[]>(`/api/trains/search?from=${encodeURIComponent(f)}&to=${encodeURIComponent(t)}&date=${encodeURIComponent(d)}`, "X-Live-Data")
      .then((r) => { setResults(r.body); setLiveState(r.header as LiveDataState | null); })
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
        <div className="hero-fx" aria-hidden>
          <i className="orb o1" /><i className="orb o2" />
          <div className="track"><svg className="loco" viewBox="0 0 120 22" width="120" height="22"><rect x="0" y="2" width="34" height="16" rx="4" /><rect x="38" y="2" width="34" height="16" rx="3" /><rect x="76" y="2" width="38" height="16" rx="8" /><g fill="#0b1f4d"><rect x="5" y="6" width="7" height="5" rx="1" /><rect x="16" y="6" width="7" height="5" rx="1" /><rect x="43" y="6" width="7" height="5" rx="1" /><rect x="54" y="6" width="7" height="5" rx="1" /><rect x="96" y="6" width="12" height="6" rx="2" /></g></svg></div>
        </div>
        <span className="eyebrow">Indian Railways reservations</span>
        <h1>Book train tickets across India</h1>
        <p>Real timetables, live seat status and instant confirmation, with automatic RAC and waitlist upgrades.</p>
        <form className="search-card" onSubmit={submit}>
          <StationInput label="From" value={from} onChange={setFrom} />
          <button type="button" className="swap" aria-label="Swap stations" onClick={() => { setFrom(to); setTo(from); }}>⇄</button>
          <StationInput label="To" value={to} onChange={setTo} />
          <div className="field">
            <label htmlFor="date">Date</label>
            <input id="date" type="date" value={day} min={new Date().toISOString().slice(0, 10)} onChange={(e) => setDay(e.target.value)} />
          </div>
          <button className="btn accent big" type="submit">Search trains</button>
        </form>
        <div className="hero-stats">
          <div><strong>Every real train</strong>timetables & running status</div>
          <div><strong>10-minute seat hold</strong>never double-booked</div>
          <div><strong>Instant refunds</strong>on cancellation</div>
        </div>
      </section>
      {!results && !loading && (
        <nav className="quick" aria-label="Live railway tools">
          <Link to="/live"><strong>Live train status</strong><span>Where is my train and how late?</span></Link>
          <Link to="/board"><strong>Station board</strong><span>Arrivals, departures and platforms</span></Link>
          <Link to="/trains"><strong>Train info</strong><span>Timetable and coach position</span></Link>
          <Link to="/pnr"><strong>PNR status</strong><span>RailFlow and Indian Railways tickets</span></Link>
        </nav>
      )}

      {error && <div className="alert error" role="alert">{error}</div>}
      {loading && <div className="skeleton-list">{[1, 2, 3].map((i) => <div key={i} className="skeleton" />)}</div>}
      {results && !loading && (
        <section className="results">
          <h2>{results.length} train{results.length === 1 ? "" : "s"} · {params.get("from")} → {params.get("to")} · {date(params.get("date")!)}</h2>
          <LiveDataNote state={liveState} />
          {results.length === 0 && <p className="muted">No direct trains on this date. Try another day.</p>}
          {results.map((r) => r.runId == null
            ? <RealTrainCard key={`rc-${r.trainNumber}-${r.from.code}`} r={r} onOpened={(runId) =>
                navigate(`/book/${runId}?from=${r.from.code}&to=${r.to.code}`)} />
            : <TrainCard key={r.runId} r={r} onPick={(cls) =>
                navigate(`/book/${r.runId}?from=${r.from.code}&to=${r.to.code}&cls=${cls}`)} />)}
        </section>
      )}
      {!results && !loading && (
        <section className="tips">
          <div><span className="ico" aria-hidden>⏱</span><strong>Never double-booked</strong><span>Seats are held atomically for 10 minutes while you pay.</span></div>
          <div><span className="ico" aria-hidden>↑</span><strong>RAC & waitlist</strong><span>Full train? Join the queue and get upgraded automatically on cancellations.</span></div>
          <div><span className="ico" aria-hidden>₹</span><strong>Instant refunds</strong><span>Cancel online; refunds follow the published policy.</span></div>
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
          {r.source === "RAILCORE" && <Link className="chip real" to={`/live/${r.trainNumber}?date=${r.runDate}`} title="Real Indian Railways train · live running status">Real train · live status</Link>}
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

function LiveDataNote({ state }: { state: LiveDataState | null }) {
  if (state === "STALE") return <p className="muted small">Real timetable shown from cache: the live source is not answering right now.</p>;
  if (state === "UNAVAILABLE") return <div className="alert warn">The live Indian Railways timetable is unavailable right now; showing RailFlow trains only.</div>;
  return null;
}

/** A real train from the RailCore timetable that has no RailFlow run yet: opening it imports the timetable once. */
function RealTrainCard({ r, onOpened }: { r: TrainResult; onOpened: (runId: number) => void }) {
  const user = useAuth();
  const navigate = useNavigate();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const open = async () => {
    if (!user) return navigate(`/login?next=${encodeURIComponent(location.pathname + location.search)}`);
    setBusy(true);
    setError(null);
    try {
      // runDate is the boarding date here; the server works out the day the train left its origin.
      const run = await post<{ runId: number }>("/api/trains/open-run", { trainNumber: r.trainNumber, runDate: r.runDate, boardingStation: r.from.code });
      onOpened(run.runId);
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setBusy(false);
    }
  };
  return (
    <article className="train-card">
      <header>
        <div>
          <h3>{r.trainName} <span className="muted">#{r.trainNumber}</span></h3>
          <span className="chip">{r.trainType}</span>
          <Link className="chip real" to={`/live/${r.trainNumber}?date=${r.runDate}`} title="Real Indian Railways train · live running status">Real train · live status</Link>
        </div>
      </header>
      <div className="timeline">
        <div><strong>{time(r.departureTime)}</strong><span>{r.from.code} · {date(r.departureTime)}</span></div>
        <div className="line"><span>{duration(r.durationMinutes)} · {r.distanceKm} km</span></div>
        <div className="right"><strong>{time(r.arrivalTime)}</strong><span>{r.to.code} · {date(r.arrivalTime)}</span></div>
      </div>
      {r.liveClasses && r.liveClasses.length > 0 && (
        <div className="classes">
          {r.liveClasses.map((c) => (
            <div key={c.classCode} className="class-tile static" title={c.updatedAt ? `Indian Railways status, read ${new Date(c.updatedAt).toLocaleString("en-IN")}` : undefined}>
              <span className="cls">{c.classCode}<small>{CLASS_NAMES[c.classCode] ?? ""}</small></span>
              <span className="fare">{c.fare != null ? inr(c.fare) : ""}</span>
              {c.status && <span className={`badge ${LIVE_BADGE[c.status] ?? "badge-loading"}`}>{c.text || c.status}</span>}
            </div>
          ))}
        </div>
      )}
      <div className="real-open">
        <span className="muted small">Real Indian Railways train{r.liveClasses?.some((c) => c.status) ? " · status shown is Indian Railways' (can be hours old)" : ""}. Seats are sold by RailFlow (demo payments).</span>
        <button className="btn primary" onClick={open} disabled={busy}>{busy ? "Opening…" : user ? "See classes & seats" : "Sign in to book"}</button>
      </div>
      {error && <div className="alert error" role="alert">{error}</div>}
    </article>
  );
}
