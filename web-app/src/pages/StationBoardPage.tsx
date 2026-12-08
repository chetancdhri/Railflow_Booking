import { useEffect, useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { liveError, LiveMeta } from "../components/LiveMeta";
import { StationInput } from "../components/StationInput";
import { api, ApiError, istTime as time } from "../lib/api";
import type { LiveData, Station, StationBoard } from "../lib/types";

const LIVE: Record<string, string> = {
  "at-station": "At platform", upcoming: "Expected", "not-started": "Not started", departed: "Departed",
  cancelled: "Cancelled", scheduled: "Scheduled",
};

export function StationBoardPage() {
  const { code } = useParams();
  const navigate = useNavigate();
  const [station, setStation] = useState<Station | null>(null);
  const [hours, setHours] = useState(4);
  const [d, setD] = useState<LiveData<StationBoard> | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!code) return;
    setError(null);
    setD(null);
    api<LiveData<StationBoard>>(`/api/rail/stations/${code}/board?hours=${hours}`)
      .then(setD)
      .catch((e: ApiError) => setError(liveError(e.code, e.message)));
  }, [code, hours]);

  return (
    <div className="narrow wide">
      <form className="panel" onSubmit={(e) => { e.preventDefault(); if (station) navigate(`/board/${station.code}`); }}>
        <h2>Station arrivals & departures</h2>
        <div className="row">
          <StationInput label="Station" value={station} onChange={setStation} />
          <select aria-label="Hours ahead" value={hours} onChange={(e) => setHours(Number(e.target.value))}>
            {[2, 4, 6, 8].map((h) => <option key={h} value={h}>Next {h} hours</option>)}
          </select>
          <button className="btn primary">Show board</button>
        </div>
      </form>
      {code && !d && !error && <div className="skeleton tall" aria-busy />}
      {error && <div className="alert error" role="alert">{error}</div>}
      {d && (
        <section className="panel">
          <h2>{d.data.station.name} <span className="muted">{d.data.station.code}</span></h2>
          <p className="muted">{d.data.count} trains · {d.data.window.from}–{d.data.window.to}</p>
          <table className="table">
            <thead><tr><th>Train</th><th>Pf</th><th>Arr</th><th>Dep</th><th>Status</th></tr></thead>
            <tbody>
              {(d.data.trains ?? []).map((t) => (
                <tr key={`${t.train.number}-${t.live.startDate}`}>
                  <td><Link to={`/live/${t.train.number}?date=${t.live.startDate}`}>{t.train.number}</Link> {t.train.name}<br />
                    <span className="muted small">{t.train.source} → {t.train.destination}</span></td>
                  <td>{t.stop.platform ?? "—"}</td>
                  <td>{t.stop.arrival ?? "—"}{t.live.expectedArrivalTime && <small className="muted"><br />exp {time(t.live.expectedArrivalTime)}</small>}</td>
                  <td>{t.stop.departure ?? "—"}{t.live.expectedDepartureTime && <small className="muted"><br />exp {time(t.live.expectedDepartureTime)}</small>}</td>
                  <td>{LIVE[t.live.type] ?? t.live.type}{(t.live.delayMinutes ?? 0) > 0 && <span className="late"> +{t.live.delayMinutes}m</span>}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <LiveMeta d={d} />
        </section>
      )}
    </div>
  );
}
