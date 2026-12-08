import { useEffect, useMemo, useState } from "react";
import { hhmm } from "../lib/api";
import type { RcLiveStatus, RcLiveStop } from "../lib/types";

/** How far ahead of the last report we are willing to extrapolate the train's position. */
const MAX_EXTRAPOLATE_MS = 30 * 60_000;

/**
 * Animated route map for a live train: stopping stations placed by distance, the travelled stretch
 * filled in, and the train drawn at its position. While the train is running and RailCore gave a
 * speed, the position is moved forward from the last report at that speed (never past the next stop).
 */
export function LiveTrack({ s }: { s: RcLiveStatus }) {
  const stops = useMemo(() => (s.stations ?? []).filter((r) => r.stop_type !== "PASSING" && r.distance_km != null), [s.stations]);
  const total = s.total_distance_km ?? stops.at(-1)?.distance_km ?? 0;
  const running = s.status === "RUNNING";
  const cancelled = !!s.cancellation && s.cancellation.status !== "NOT_CANCELLED";
  const reported = covered(s, total);
  const nextKm = useMemo(() => nextStopKm(s, stops, reported), [s, stops, reported]);

  const now = useNow(running ? 5000 : 0);
  const km = useMemo(() => {
    if (!running || !s.speed_kmph || !s.last_reported_at) return reported;
    const since = Math.min(MAX_EXTRAPOLATE_MS, Math.max(0, now - Date.parse(s.last_reported_at)));
    const ahead = reported + (s.speed_kmph * since) / 3_600_000;
    return Math.min(ahead, nextKm != null ? Math.max(reported, nextKm - 0.5) : total, total);
  }, [running, s.speed_kmph, s.last_reported_at, reported, nextKm, total, now]);
  const estimated = km > reported + 0.05;

  // Start at the origin and roll to the real position, so the first paint animates.
  const target = total > 0 ? Math.min(100, (km / total) * 100) : 0;
  const [pct, setPct] = useState(0);
  useEffect(() => { const id = requestAnimationFrame(() => setPct(target)); return () => cancelAnimationFrame(id); }, [target]);

  if (!stops.length || total <= 0) return null;
  const at = (r: RcLiveStop) => ((r.distance_km ?? 0) / total) * 100;
  const nextCode = s.next_stop?.station_code ?? s.next_station_code;
  const labels = layoutLabels(stops.filter((r, i) => i === 0 || i === stops.length - 1 || r.station_code === s.current_station_code || r.station_code === nextCode), at);
  const mode = cancelled ? "cancelled" : s.status === "COMPLETED" ? "done" : running ? "running" : s.status === "AT_STATION" ? "halted" : "idle";
  const delay = s.delay_minutes ?? 0;

  return (
    <figure className={`lt lt-${mode}`} aria-label={`Route map: ${Math.round(km)} of ${Math.round(total)} km covered`}>
      <div className="lt-inner">
        <div className="lt-rail" />
        <div className="lt-fill" style={{ width: `${pct}%` }} />
        {stops.map((r) => (
          <span key={r.sequence} title={`${r.station_name} · ${r.distance_km} km`}
            className={`lt-node${r.travelled || (r.distance_km ?? 0) <= km ? " passed" : ""}${r.station_code === nextCode ? " next" : ""}${r.station_code === s.current_station_code ? " here" : ""}`}
            style={{ left: `${at(r)}%` }} />
        ))}
        <div className="lt-train" style={{ left: `${pct}%` }}>
          <div className="lt-bubble">
            {mode === "running" && s.speed_kmph ? `${Math.round(s.speed_kmph)} km/h` : mode === "halted" ? "At station" : mode === "done" ? "Arrived" : mode === "cancelled" ? "Cancelled" : "Not started"}
            {delay > 0 && mode !== "cancelled" && <b className="late"> · +{delay}m</b>}
          </div>
          <div className="lt-body">
            <span className="lt-lines" aria-hidden><i /><i /><i /></span>
            <Train />
          </div>
          <span className="lt-ping" aria-hidden />
        </div>
        {labels.map(({ r, row }) => (
          <div key={r.sequence} className={`lt-label row${row}${r.station_code === nextCode ? " next" : ""}`} style={{ left: `${at(r)}%` }}>
            <b>{r.station_code}</b>
            <small>{hhmm(r.etd ?? r.eta ?? r.scheduled_departure ?? r.scheduled_arrival)}</small>
          </div>
        ))}
      </div>
      <figcaption className="muted small">
        {Math.round(km)} of {Math.round(total)} km covered
        {estimated && <> · <span className="lt-est">position estimated from the last report ({hhmm(s.last_reported_at)}) at {Math.round(s.speed_kmph!)} km/h</span></>}
      </figcaption>
    </figure>
  );
}

function Train() {
  // Side view, facing right: locomotive at the front, two coaches behind it.
  return (
    <svg viewBox="0 0 132 34" width="132" height="34" aria-hidden>
      <g className="lt-car">
        <rect x="1" y="4" width="38" height="20" rx="4" className="coach" />
        <rect x="43" y="4" width="38" height="20" rx="4" className="coach" />
        <path d="M85 4h30c8 0 15 7 16 16v4H85z" className="loco" />
        <g className="win">
          <rect x="6" y="9" width="8" height="6" rx="1.5" /><rect x="17" y="9" width="8" height="6" rx="1.5" /><rect x="28" y="9" width="7" height="6" rx="1.5" />
          <rect x="48" y="9" width="8" height="6" rx="1.5" /><rect x="59" y="9" width="8" height="6" rx="1.5" /><rect x="70" y="9" width="7" height="6" rx="1.5" />
          <path d="M112 8h4c5 0 9 4 10 9h-14z" />
        </g>
        <rect x="85" y="18" width="46" height="2.5" className="stripe" />
        <circle cx="131" cy="21" r="1.6" className="lamp" />
      </g>
      {[9, 31, 51, 73, 94, 120].map((cx) => (
        <g key={cx} className="wheel" style={{ transformOrigin: `${cx}px 28px` }}>
          <circle cx={cx} cy="28" r="4.5" /><path d={`M${cx - 4.5} 28h9M${cx} 23.5v9`} />
        </g>
      ))}
    </svg>
  );
}

function covered(s: RcLiveStatus, total: number) {
  if (s.distance_covered_km != null) return Math.min(total, s.distance_covered_km);
  if (s.progress_percent != null) return (total * Math.min(100, s.progress_percent)) / 100;
  return 0;
}

function nextStopKm(s: RcLiveStatus, stops: RcLiveStop[], km: number) {
  const code = s.next_stop?.station_code ?? s.next_station_code;
  const named = stops.find((r) => r.station_code === code)?.distance_km;
  return named ?? stops.find((r) => (r.distance_km ?? 0) > km)?.distance_km;
}

/** Two label rows: a label drops to the second row when it would overlap the previous one on the first. */
function layoutLabels(rs: RcLiveStop[], at: (r: RcLiveStop) => number) {
  let last = -Infinity;
  return rs.map((r) => {
    const x = at(r);
    const row = x - last < 12 ? 2 : 1;
    if (row === 1) last = x;
    return { r, row };
  });
}

function useNow(everyMs: number) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!everyMs) return;
    const t = setInterval(() => setNow(Date.now()), everyMs);
    return () => clearInterval(t);
  }, [everyMs]);
  return now;
}
