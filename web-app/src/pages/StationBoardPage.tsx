import { useEffect, useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { liveError, LiveMeta } from "../components/LiveMeta";
import { StationInput } from "../components/StationInput";
import { api, ApiError, hhmm } from "../lib/api";
import type { LiveData, RcStationBoard, Station } from "../lib/types";

const STATUS: Record<string, string> = {
  NOT_STARTED: "Not started", ON_ROUTE: "On the way", AT_STATION: "At platform", ARRIVED: "Arrived", DEPARTED: "Departed",
  SEVERELY_DELAYED: "Severely delayed", CANCELLED: "Cancelled", DIVERTED: "Diverted", UNKNOWN: "No report",
};

export function StationBoardPage() {
  const { code } = useParams();
  const navigate = useNavigate();
  const [station, setStation] = useState<Station | null>(null);
  const [hours, setHours] = useState(4);
  const [d, setD] = useState<LiveData<RcStationBoard> | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!code) return;
    setError(null);
    setD(null);
    api<LiveData<RcStationBoard>>(`/api/rail/stations/${encodeURIComponent(code)}/board?hours=${hours}`)
      .then(setD)
      .catch((e: ApiError) => setError(liveError(e.code, e.message)));
  }, [code, hours]);

  const trains = d?.data.trains ?? [];
  return (
    <div className="narrow wide">
      <div className="page-head">
        <div>
          <span className="eyebrow">Live data</span>
          <h1>Station board</h1>
          <p>Arrivals and departures from two hours ago to the next few hours, with platforms and delays.</p>
        </div>
      </div>
      <form className="panel" onSubmit={(e) => { e.preventDefault(); if (station) navigate(`/board/${station.code}`); }}>
        <div className="form-grid">
          <StationInput label="Station" value={station} onChange={setStation} />
          <div className="field">
            <label htmlFor="hours">Look ahead</label>
            <select id="hours" value={hours} onChange={(e) => setHours(Number(e.target.value))}>
              <option value={4}>Next 4 hours</option>
              <option value={8}>Next 8 hours</option>
            </select>
          </div>
          <button className="btn primary" disabled={!station}>Show board</button>
        </div>
      </form>
      {code && !d && !error && <div className="skeleton tall" aria-busy />}
      {error && <div className="alert error" role="alert">{error}</div>}
      {d && (
        <section className="panel">
          <div className="panel-head">
            <div>
              <h2>{station?.code === d.data.station_code ? station.name : d.data.station_code} <span className="muted">{d.data.station_code}</span></h2>
              <p className="muted small" style={{ margin: 0 }}>{trains.length} trains · {hhmm(d.data.window?.from)}–{hhmm(d.data.window?.to)} IST</p>
            </div>
          </div>
          {trains.length === 0 ? <div className="empty"><strong>No trains in this window</strong>Try the 8-hour view.</div> : (
            <div className="table-wrap">
              <table className="table">
                <thead><tr><th>Train</th><th>Pf</th><th>Arrives</th><th>Departs</th><th>Status</th></tr></thead>
                <tbody>
                  {trains.map((t) => {
                    const late = Math.max(t.arrival_delay_minutes ?? 0, t.departure_delay_minutes ?? 0);
                    return (
                      <tr key={`${t.train_number}-${t.start_date}`}>
                        <td><Link to={`/live/${t.train_number}${t.start_date ? `?date=${t.start_date}` : ""}`}><b>{t.train_number}</b></Link> {t.extended_train_name ?? t.train_name}<br />
                          <span className="muted small">{t.source_station_name ?? t.source_station_code} → {t.destination_station_name ?? t.destination_station_code}</span></td>
                        <td>{t.platform_number ?? "—"}{t.platform_basis && t.platform_basis !== "announced" && t.platform_number && <small className="muted"><br />{t.platform_basis}</small>}</td>
                        <td><Exp sched={t.scheduled_arrival} est={t.estimated_arrival} /></td>
                        <td><Exp sched={t.scheduled_departure} est={t.estimated_departure} /></td>
                        <td>{STATUS[t.status] ?? t.status}{late > 0 && <span className="late"> +{late}m</span>}</td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
          <LiveMeta d={d} />
        </section>
      )}
    </div>
  );
}

function Exp({ sched, est }: { sched?: string; est?: string }) {
  if (!sched && !est) return <>—</>;
  return <>{hhmm(sched ?? est)}{est && sched && hhmm(est) !== hhmm(sched) && <small className="muted"><br />exp {hhmm(est)}</small>}</>;
}
