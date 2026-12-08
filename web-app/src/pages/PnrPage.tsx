import { useState } from "react";
import { useNavigate } from "react-router-dom";
import { liveError, LiveMeta } from "../components/LiveMeta";
import { useAuth } from "../components/useAuth";
import { api, ApiError, inr } from "../lib/api";
import type { LiveData, RcPnr } from "../lib/types";

const STATE_CLASS: Record<string, string> = { CONFIRMED: "badge-ok", RAC: "badge-rac", WAITLIST: "badge-wl", CANCELLED: "badge-bad" };

/** RailFlow tickets and Indian Railways tickets share the 10-digit PNR format, so the user says which one they mean. */
export function PnrPage() {
  const [pnr, setPnr] = useState("");
  const [kind, setKind] = useState<"railflow" | "irctc">("railflow");
  const [result, setResult] = useState<LiveData<RcPnr> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const navigate = useNavigate();
  const user = useAuth();

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    const p = pnr.replace(/\D/g, "");
    if (p.length !== 10) return setError("A PNR has exactly 10 digits.");
    setError(null);
    if (kind === "railflow") return navigate(`/pnr/${p}`);
    if (!user) return navigate(`/login?next=/pnr`);
    setBusy(true);
    setResult(null);
    try {
      setResult(await api<LiveData<RcPnr>>(`/api/rail/pnr/${p}`));
    } catch (err) {
      const a = err as ApiError;
      setError(liveError(a.code, a.message));
    } finally {
      setBusy(false);
    }
  };

  const t = result?.data;
  const chance = t?.prediction?.confirmation_probability;
  return (
    <div className="narrow">
      <div className="page-head">
        <div>
          <span className="eyebrow">Tickets</span>
          <h1>PNR status</h1>
          <p>Check a RailFlow booking or any Indian Railways ticket.</p>
        </div>
      </div>
      <form className="panel" onSubmit={submit}>
        <div className="tabs" role="tablist">
          <button type="button" role="tab" aria-selected={kind === "railflow"} className={kind === "railflow" ? "active" : ""} onClick={() => setKind("railflow")}>RailFlow ticket</button>
          <button type="button" role="tab" aria-selected={kind === "irctc"} className={kind === "irctc" ? "active" : ""} onClick={() => setKind("irctc")}>Indian Railways ticket</button>
        </div>
        <p className="muted small">{kind === "railflow"
          ? "A ticket booked on RailFlow, including RAC and waitlist positions."
          : "A ticket booked with Indian Railways (IRCTC or a counter), looked up live with its chance of confirmation."}</p>
        <div className="row">
          <div className="field">
            <label htmlFor="pnr">PNR number</label>
            <input id="pnr" placeholder="10-digit PNR" inputMode="numeric" maxLength={12} value={pnr} onChange={(e) => setPnr(e.target.value)} />
          </div>
          <button className="btn primary" style={{ alignSelf: "flex-end" }} disabled={busy}>{busy ? "Checking…" : "Check status"}</button>
        </div>
      </form>
      {error && <div className="alert error" role="alert">{error}</div>}
      {t && result && (
        <section className="panel">
          <div className="panel-head">
            <div>
              <h2>{t.train_name ?? "Train"} <span className="muted">#{t.train_number}</span></h2>
              <p className="muted small" style={{ margin: 0 }}>
                PNR {t.pnr_number} · {t.journey_date} · {t.class_code} · {t.quota} ·{" "}
                {t.boarding_station?.station_name ?? t.from_station?.station_name} → {t.to_station?.station_name}
              </p>
            </div>
            <span className={`badge ${t.chart_status === "CHART_PREPARED" ? "badge-ok" : "badge-loading"}`}>
              {t.chart_status === "CHART_PREPARED" ? "Chart prepared" : "Chart not prepared"}
            </span>
          </div>
          <div className="stat-grid">
            {t.boarding_time && <div><span>Departs</span><strong>{t.boarding_time}</strong></div>}
            {t.arrival_time && <div><span>Arrives</span><strong>{t.arrival_time}</strong></div>}
            {t.expected_platform && <div><span>Platform</span><strong>{t.expected_platform}</strong></div>}
            {t.ticket_fare != null && <div><span>Fare</span><strong>{inr(t.ticket_fare)}</strong></div>}
            {chance != null && <div><span>Chance to confirm</span><strong>{Math.round(chance <= 1 ? chance * 100 : chance)}%</strong></div>}
          </div>
          {t.prediction?.summary && <div className="alert info">{t.prediction.summary}</div>}
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>#</th><th>Booked as</th><th>Now</th><th>Coach / berth</th></tr></thead>
              <tbody>
                {(t.passengers ?? []).map((p) => (
                  <tr key={p.passenger_number}>
                    <td>{p.passenger_number}</td><td>{p.booking_status ?? "—"}</td>
                    <td><span className={`badge ${STATE_CLASS[p.state ?? ""] ?? "badge-loading"}`}>{p.current_status ?? p.state ?? "—"}</span></td>
                    <td>{p.coach ? `${p.coach} · ${p.berth_number ?? ""} ${p.berth_type ?? ""}` : "—"}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <LiveMeta d={result} />
        </section>
      )}
    </div>
  );
}
