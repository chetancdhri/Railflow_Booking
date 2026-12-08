import { useEffect, useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { liveError, LiveMeta } from "../components/LiveMeta";
import { api, ApiError, CLASS_NAMES, DAYS, duration } from "../lib/api";
import type { LiveData, RcCoachPosition, RcSchedule, RcTrainHit } from "../lib/types";

/** Timetable, running days, classes and the coach order of any Indian Railways train. */
export function TrainInfoPage() {
  const { number } = useParams();
  const navigate = useNavigate();
  const [query, setQuery] = useState(number ?? "");
  const [hits, setHits] = useState<RcTrainHit[] | null>(null);
  const [schedule, setSchedule] = useState<LiveData<RcSchedule> | null>(null);
  const [rake, setRake] = useState<LiveData<RcCoachPosition> | null>(null);
  const [rakeError, setRakeError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    setQuery(number ?? "");
    setSchedule(null); setRake(null); setRakeError(null); setError(null);
    if (!number) return;
    api<LiveData<RcSchedule>>(`/api/rail/trains/${encodeURIComponent(number)}/schedule`)
      .then(setSchedule).catch((e: ApiError) => setError(liveError(e.code, e.message)));
    api<LiveData<RcCoachPosition>>(`/api/rail/trains/${encodeURIComponent(number)}/coaches`)
      .then(setRake).catch((e: ApiError) => setRakeError(liveError(e.code, e.message)));
  }, [number]);

  const search = async (e: React.FormEvent) => {
    e.preventDefault();
    const q = query.trim();
    if (!q) return;
    if (/^[0-9A-Za-z]{4,6}$/.test(q) && /\d/.test(q)) return navigate(`/trains/${q.toUpperCase()}`);
    setBusy(true); setError(null); setHits(null);
    try {
      const r = await api<LiveData<{ results: RcTrainHit[] }>>(`/api/rail/trains/search?q=${encodeURIComponent(q)}`);
      setHits(r.data.results ?? []);
    } catch (err) {
      const a = err as ApiError;
      setError(liveError(a.code, a.message));
    } finally {
      setBusy(false);
    }
  };

  const s = schedule?.data;
  const halts = (s?.stops ?? []).filter((x) => x.is_stop !== false && x.stop_type !== "PASSING");
  return (
    <div className="narrow wide">
      <div className="page-head">
        <div>
          <span className="eyebrow">Trains</span>
          <h1>Train information</h1>
          <p>Timetable, running days, classes and coach position for any Indian Railways train.</p>
        </div>
      </div>
      <form className="panel" onSubmit={search}>
        <div className="row">
          <div className="field">
            <label htmlFor="tq">Train number or name</label>
            <input id="tq" placeholder="e.g. 12952 or Rajdhani" value={query} onChange={(e) => setQuery(e.target.value)} />
          </div>
          <button className="btn primary" style={{ alignSelf: "flex-end" }} disabled={busy}>{busy ? "Searching…" : "Find train"}</button>
        </div>
        {hits && (hits.length === 0 ? <p className="muted">No trains match “{query}”.</p> : (
          <ul className="options" style={{ position: "static", boxShadow: "none", marginTop: 12 }}>
            {hits.map((h) => (
              <li key={h.train_number} onClick={() => { setHits(null); navigate(`/trains/${h.train_number}`); }}>
                <span className="code">{h.train_number}</span>
                <span>{h.display_name ?? h.train_name}<small>{h.source_station_code} → {h.destination_station_code}{h.train_type ? ` · ${h.train_type}` : ""}</small></span>
              </li>
            ))}
          </ul>
        ))}
      </form>
      {number && !s && !error && <div className="skeleton tall" aria-busy />}
      {error && <div className="alert error" role="alert">{error}</div>}
      {s && schedule && (
        <>
          <section className="panel">
            <div className="panel-head">
              <div>
                <h2>{s.train_name} <span className="muted">#{s.train_number}</span></h2>
                <p className="muted small" style={{ margin: 0 }}>{s.source_station_code} → {s.destination_station_code}</p>
              </div>
              <div className="row">
                <Link className="btn small" to={`/live/${s.train_number}`}>Live status</Link>
                <Link className="btn primary small" to={`/?from=${s.source_station_code}&to=${s.destination_station_code}&date=${new Date(Date.now() + 86400000).toISOString().slice(0, 10)}`}>Book</Link>
              </div>
            </div>
            <div className="stat-grid">
              <div><span>Runs on</span><div className="days" style={{ marginTop: 4 }}>{DAYS.map((d) => <span key={d} className={!s.running_days?.length || s.running_days.includes(d) ? "on" : ""}>{d[0]}</span>)}</div></div>
              {s.total_duration_minutes != null && <div><span>Journey time</span><strong>{duration(s.total_duration_minutes)}</strong></div>}
              {s.distance_km != null && <div><span>Distance</span><strong>{Math.round(s.distance_km)} km</strong></div>}
              <div><span>Halts</span><strong>{halts.length}</strong></div>
              {s.rake_type && <div><span>Coaches</span><strong>{s.rake_type}</strong></div>}
              {s.pantry != null && <div><span>Pantry</span><strong>{s.pantry ? "Yes" : "No"}</strong></div>}
            </div>
            {s.classes && s.classes.length > 0 && (
              <div className="row" style={{ marginBottom: 6 }}>{s.classes.map((c) => <span key={c} className="chip">{c} · {CLASS_NAMES[c] ?? c}</span>)}</div>
            )}
          </section>

          <section className="panel">
            <h2>Coach position</h2>
            {rakeError && <p className="muted">{rakeError}</p>}
            {!rake && !rakeError && <div className="skeleton" />}
            {rake && (
              <>
                <p className="muted small">From the engine{rake.data.rake_type ? ` · ${rake.data.rake_type} rake` : ""}{rake.data.total_coaches ? ` · ${rake.data.total_coaches} coaches` : ""}</p>
                <div className="rake" role="list">
                  {rake.data.coach_position.map((c) => (
                    <div key={c.sequence} role="listitem" className={`car ${c.is_locomotive ? "loco" : `c-${c.class_code}`} ${c.coach_type !== "RESERVED" && !c.is_locomotive ? "other" : ""}`}
                      title={c.class_name}>
                      <b>{c.coach_name}</b><small>{c.is_locomotive ? "Engine" : c.class_code}</small>
                    </div>
                  ))}
                </div>
                {rake.data.reversal_stations && rake.data.reversal_stations.length > 0 && (
                  <p className="muted small">The order reverses at {rake.data.reversal_stations.map((r) => r.station_name).join(", ")}.</p>
                )}
              </>
            )}
          </section>

          <section className="panel">
            <h2>Timetable</h2>
            <div className="table-wrap">
              <table className="table">
                <thead><tr><th>#</th><th>Station</th><th>Arrives</th><th>Departs</th><th>Halt</th><th>Day</th><th>Km</th><th>Pf</th></tr></thead>
                <tbody>
                  {halts.map((x, i) => (
                    <tr key={x.sequence}>
                      <td className="muted">{i + 1}</td>
                      <td>{x.station_name} <span className="muted small">{x.station_code}</span></td>
                      <td>{x.arrival_time ?? <span className="muted">Starts</span>}</td>
                      <td>{x.departure_time ?? <span className="muted">Ends</span>}</td>
                      <td>{x.halt_minutes ? `${x.halt_minutes} min` : "—"}</td>
                      <td>{x.day ?? 1}</td>
                      <td>{x.distance_km != null ? Math.round(x.distance_km) : "—"}</td>
                      <td>{x.platform_number ?? "—"}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <LiveMeta d={schedule} />
          </section>
        </>
      )}
    </div>
  );
}
