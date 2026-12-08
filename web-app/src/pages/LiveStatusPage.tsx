import { useEffect, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { liveError, LiveMeta } from "../components/LiveMeta";
import { api, ApiError, istTime as time } from "../lib/api";
import type { LiveData, LiveStatus, LiveStop } from "../lib/types";

const STATUS: Record<string, string> = {
  "not-started": "Not started yet", running: "Running", "at-station": "At station", completed: "Reached destination",
  cancelled: "Cancelled", "no-data": "No live data",
};

export function LiveStatusPage() {
  const { number } = useParams();
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const [query, setQuery] = useState(number ?? "");
  const [d, setD] = useState<LiveData<LiveStatus> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const date = params.get("date");

  useEffect(() => {
    if (!number) return;
    setLoading(true);
    setError(null);
    setD(null);
    api<LiveData<LiveStatus>>(`/api/rail/trains/${encodeURIComponent(number)}/live${date ? `?date=${date}` : ""}`)
      .then(setD)
      .catch((e: ApiError) => setError(liveError(e.code, e.message)))
      .finally(() => setLoading(false));
  }, [number, date]);

  // Upstream may omit the route (no live data, cancelled run): render an empty table rather than crash.
  const s = d?.data ? { ...d.data, route: d.data.route ?? [], exceptions: d.data.exceptions ?? [] } : undefined;
  const hereIdx = s?.route.findIndex((r) => r.stationCode === s.currentLocation?.stationCode) ?? -1;
  return (
    <div className="narrow wide">
      <form className="panel" onSubmit={(e) => { e.preventDefault(); if (query.trim()) navigate(`/live/${query.trim()}`); }}>
        <h2>Live train status</h2>
        <p className="muted">Where is the train right now, and how late is it? Works for any Indian Railways train.</p>
        <div className="row">
          <input aria-label="Train number" placeholder="Train number, e.g. 12952" value={query} onChange={(e) => setQuery(e.target.value)} />
          <button className="btn primary">Track</button>
        </div>
      </form>
      {loading && <div className="skeleton tall" aria-busy />}
      {error && <div className="alert error" role="alert">{error}</div>}
      {s && d && (
        <section className="panel">
          <h2>{s.trainName} <span className="muted">#{s.trainNumber}</span></h2>
          <p className="muted">Journey that left its origin on {s.startDate}</p>
          <div className="live-head">
            <div><span>Status</span><strong>{STATUS[s.status] ?? s.status}</strong></div>
            <div><span>Delay</span><strong className={(s.delayMinutes ?? 0) > 0 ? "late" : "ontime"}>{(s.delayMinutes ?? 0) > 0 ? `${s.delayMinutes} min late` : "On time"}</strong></div>
            {s.currentLocation && <div><span>Now</span><strong>{s.currentLocation.stationName}</strong><small className="muted">{s.currentLocation.status}{s.currentLocation.speedKmh ? ` · ${Math.round(s.currentLocation.speedKmh)} km/h` : ""}</small></div>}
            {s.nextHalt && <div><span>Next halt</span><strong>{s.nextHalt.stationName}</strong></div>}
          </div>
          <table className="table">
            <thead><tr><th>Station</th><th>Pf</th><th>Arrives</th><th>Departs</th><th>Delay</th></tr></thead>
            <tbody>
              {s.route.map((r, i) => (
                <tr key={r.sequence} className={i === hereIdx ? "here" : r.status === "departed" ? "passed" : ""}>
                  <td>{r.stationName} <span className="muted small">{r.stationCode}</span></td>
                  <td>{r.platform ?? "—"}</td>
                  <td><Times sched={r.scheduledArrival} actual={r.actualArrival} /></td>
                  <td><Times sched={r.scheduledDeparture} actual={r.actualDeparture} /></td>
                  <td><Delay r={r} /></td>
                </tr>
              ))}
            </tbody>
          </table>
          <LiveMeta d={d} />
          <p className="small"><Link to={`/?from=${s.route[0]?.stationCode}&to=${s.route[s.route.length - 1]?.stationCode}&date=${new Date(Date.now() + 86400000).toISOString().slice(0, 10)}`}>Book this route →</Link></p>
        </section>
      )}
    </div>
  );
}

function Times({ sched, actual }: { sched?: string; actual?: string }) {
  if (!sched) return <>—</>;
  return actual && actual !== sched ? <><s className="muted">{time(sched)}</s> {time(actual)}</> : <>{time(sched)}</>;
}

function Delay({ r }: { r: LiveStop }) {
  const late = Math.max(r.delayArrival ?? 0, r.delayDeparture ?? 0);
  return late > 0 ? <span className="late">+{late}m</span> : <span className="ontime">{r.actualArrival || r.actualDeparture ? "On time" : ""}</span>;
}
