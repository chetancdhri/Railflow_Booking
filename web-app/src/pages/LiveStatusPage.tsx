import { useEffect, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { liveError, LiveMeta } from "../components/LiveMeta";
import { LiveTrack } from "../components/LiveTrack";
import { api, ApiError, hhmm } from "../lib/api";
import type { LiveData, RcLiveStatus, RcLiveStop } from "../lib/types";

const STATUS: Record<string, string> = {
  NOT_STARTED: "Not started yet", RUNNING: "Running", AT_STATION: "At a station", COMPLETED: "Reached destination",
  CANCELLED: "Cancelled", DIVERTED: "Diverted", UNKNOWN: "No recent report",
};

export function LiveStatusPage() {
  const { number } = useParams();
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const [query, setQuery] = useState(number ?? "");
  const [allStations, setAllStations] = useState(false);
  const [d, setD] = useState<LiveData<RcLiveStatus> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const date = params.get("date");

  useEffect(() => {
    setQuery(number ?? "");
    if (!number) return;
    setLoading(true);
    setError(null);
    setD(null);
    api<LiveData<RcLiveStatus>>(`/api/rail/trains/${encodeURIComponent(number)}/live${date ? `?date=${encodeURIComponent(date)}` : ""}`)
      .then(setD)
      .catch((e: ApiError) => setError(liveError(e.code, e.message)))
      .finally(() => setLoading(false));
  }, [number, date]);

  const s = d?.data;
  const stations = (s?.stations ?? []).filter((r) => allStations || r.stop_type !== "PASSING");
  const delay = s?.delay_minutes ?? 0;
  const cancelled = s?.cancellation && s.cancellation.status !== "NOT_CANCELLED";

  return (
    <div className="narrow wide">
      <div className="page-head">
        <div>
          <span className="eyebrow">Live data</span>
          <h1>Live train status</h1>
          <p>Where the train is now, how late it is, and the expected time at every station.</p>
        </div>
      </div>
      <form className="panel" onSubmit={(e) => { e.preventDefault(); const q = query.trim().toUpperCase(); if (q) navigate(`/live/${encodeURIComponent(q)}`); }}>
        <div className="row">
          <div className="field">
            <label htmlFor="train">Train number</label>
            <input id="train" placeholder="e.g. 12952" inputMode="numeric" maxLength={6} value={query} onChange={(e) => setQuery(e.target.value)} />
          </div>
          <button className="btn primary" style={{ alignSelf: "flex-end" }}>Track train</button>
        </div>
      </form>
      {loading && <div className="skeleton tall" aria-busy />}
      {error && <div className="alert error" role="alert">{error}</div>}
      {s && d && (
        <section className="panel">
          <div className="panel-head">
            <div>
              <h2>{s.train_name} <span className="muted">#{s.train_number}</span></h2>
              <p className="muted small" style={{ margin: 0 }}>
                {s.source_station_code} → {s.destination_station_code} · run that left on {s.journey_date}
                {s.train_type_label ? ` · ${s.train_type_label}` : ""}
              </p>
            </div>
            <Link className="btn small" to={`/trains/${s.train_number}`}>Timetable & coaches</Link>
          </div>
          {s.status_text && <div className={`alert ${cancelled ? "error" : delay > 15 ? "warn" : "info"}`}>{s.status_text}</div>}
          {cancelled && s.cancellation?.message && <div className="alert error">{s.cancellation.message}</div>}
          {s.official_notice?.message && <div className="alert warn">Railway notice: {s.official_notice.message}</div>}
          <div className="live-head">
            <div><span>Status</span><strong>{STATUS[s.status] ?? s.status}</strong></div>
            <div><span>Delay</span><strong className={delay > 0 ? "late" : "ontime"}>{delay > 0 ? `${delay} min late` : delay < 0 ? `${-delay} min early` : "On time"}</strong></div>
            {s.current_station_name && <div><span>Last at</span><strong>{s.current_station_name}</strong>
              {s.speed_kmph ? <small className="muted">≈ {Math.round(s.speed_kmph)} km/h</small> : null}</div>}
            {s.next_stop && <div><span>Next stop</span><strong>{s.next_stop.station_name}</strong>
              <small className="muted">expected {hhmm(s.next_stop.eta)}{s.next_stop.platform_number ? ` · Pf ${s.next_stop.platform_number}` : ""}</small></div>}
            {s.eta_destination_at && <div><span>Arrives {s.destination_station_code}</span><strong>{hhmm(s.eta_destination_at)}</strong></div>}
          </div>
          {(s.stations ?? []).some((r) => r.distance_km != null) ? <LiveTrack s={s} /> : s.progress_percent != null && (
            <div>
              <div className="progress" aria-label={`${Math.round(s.progress_percent)}% of the route covered`}><i style={{ width: `${Math.min(100, s.progress_percent)}%` }} /></div>
              <p className="muted small" style={{ margin: 0 }}>{Math.round(s.distance_covered_km ?? 0)} of {Math.round(s.total_distance_km ?? 0)} km covered</p>
            </div>
          )}
          <div className="row" style={{ justifyContent: "space-between", marginTop: 14 }}>
            <strong>Route</strong>
            <label className="small muted"><input type="checkbox" style={{ width: "auto", minHeight: 0 }} checked={allStations} onChange={(e) => setAllStations(e.target.checked)} /> Show stations it passes through</label>
          </div>
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>Station</th><th>Pf</th><th>Arrives</th><th>Departs</th><th>Delay</th></tr></thead>
              <tbody>
                {stations.map((r) => (
                  <tr key={r.sequence} className={r.station_code === s.current_station_code ? "here" : r.stop_type === "PASSING" ? "passing" : r.has_departed ? "passed" : ""}>
                    <td>{r.station_code === s.current_station_code && <span className="here-train" aria-label="Train is here" />}{r.station_name} <span className="muted small">{r.station_code}{r.day && r.day > 1 ? ` · day ${r.day}` : ""}</span></td>
                    <td>{r.platform_number ?? "—"}</td>
                    <td><Times sched={r.scheduled_arrival} actual={r.eta} /></td>
                    <td><Times sched={r.scheduled_departure} actual={r.etd} /></td>
                    <td><Delay r={r} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <LiveMeta d={d} />
          <p className="small"><Link to={`/?from=${s.source_station_code}&to=${s.destination_station_code}&date=${new Date(Date.now() + 86400000).toISOString().slice(0, 10)}`}>Book this route →</Link></p>
        </section>
      )}
    </div>
  );
}

function Times({ sched, actual }: { sched?: string; actual?: string }) {
  if (!sched && !actual) return <>—</>;
  if (!sched) return <>{hhmm(actual)}</>;
  return actual && hhmm(actual) !== hhmm(sched) ? <><s className="muted">{hhmm(sched)}</s> {hhmm(actual)}</> : <>{hhmm(sched)}</>;
}

function Delay({ r }: { r: RcLiveStop }) {
  const late = Math.max(r.delay_arrival_minutes ?? 0, r.delay_departure_minutes ?? 0);
  if (late > 0) return <span className="late">+{late}m</span>;
  return <span className="ontime">{r.has_arrived || r.has_departed ? "On time" : ""}</span>;
}
