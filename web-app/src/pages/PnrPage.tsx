import { useState } from "react";
import { useNavigate } from "react-router-dom";
import { liveError, LiveMeta } from "../components/LiveMeta";
import { useAuth } from "../components/useAuth";
import { api, ApiError } from "../lib/api";
import type { IrctcPnr, LiveData } from "../lib/types";

/** RailFlow tickets and IRCTC tickets share the 10-digit PNR format, so the user says which one they mean. */
export function PnrPage() {
  const [pnr, setPnr] = useState("");
  const [kind, setKind] = useState<"railflow" | "irctc">("railflow");
  const [irctc, setIrctc] = useState<LiveData<IrctcPnr> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const navigate = useNavigate();
  const user = useAuth();

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    const p = pnr.trim();
    if (kind === "railflow") return navigate(`/pnr/${p}`);
    if (!user) return navigate(`/login?next=/pnr`);
    setBusy(true);
    setError(null);
    setIrctc(null);
    try {
      setIrctc(await api<LiveData<IrctcPnr>>(`/api/rail/pnr/${p}`));
    } catch (err) {
      const a = err as ApiError;
      setError(liveError(a.code, a.message));
    } finally {
      setBusy(false);
    }
  };

  const t = irctc?.data;
  return (
    <div className="narrow">
      <form className="panel" onSubmit={submit}>
        <h2>PNR status</h2>
        <div className="tabs" role="tablist">
          <button type="button" role="tab" aria-selected={kind === "railflow"} className={kind === "railflow" ? "active" : ""} onClick={() => setKind("railflow")}>RailFlow ticket</button>
          <button type="button" role="tab" aria-selected={kind === "irctc"} className={kind === "irctc" ? "active" : ""} onClick={() => setKind("irctc")}>IRCTC ticket</button>
        </div>
        <p className="muted">{kind === "railflow"
          ? "A ticket booked on RailFlow, including RAC and waitlist positions."
          : "A ticket booked with Indian Railways (IRCTC), looked up live."}</p>
        <div className="row">
          <input aria-label="PNR number" placeholder="10-digit PNR" inputMode="numeric" pattern="[0-9]{10}" required value={pnr} onChange={(e) => setPnr(e.target.value)} />
          <button className="btn primary" disabled={busy}>{busy ? "Checking…" : "Check"}</button>
        </div>
      </form>
      {error && <div className="alert error" role="alert">{error}</div>}
      {t && irctc && (
        <section className="panel">
          <h2>{t.train.name} <span className="muted">#{t.train.number}</span></h2>
          <p className="muted">{t.journey.date} · {t.journey.class} · {t.journey.quota} · {t.train.boardingPoint?.name} → {t.train.reservationUpto?.name}</p>
          <p><strong>{t.charting.status}</strong></p>
          <table className="table">
            <thead><tr><th>#</th><th>Booked as</th><th>Now</th><th>Berth</th></tr></thead>
            <tbody>
              {t.passengers.map((p) => (
                <tr key={p.passengerNumber}>
                  <td>{p.passengerNumber}</td><td>{p.bookingStatus}</td>
                  <td className={p.isConfirmed ? "ontime" : p.isCancelled ? "late" : ""}>{p.currentStatus}</td>
                  <td>{p.coach ? `${p.coach}-${p.berthNumber ?? ""} ${p.berthCode ?? ""}` : "—"}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <LiveMeta d={irctc} />
        </section>
      )}
    </div>
  );
}
