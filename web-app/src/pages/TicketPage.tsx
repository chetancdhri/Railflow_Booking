import { useEffect, useState } from "react";
import { Link, useParams } from "react-router-dom";
import { StatusBadge } from "../components/StatusBadge";
import { api, CLASS_NAMES, date, inr, post, time } from "../lib/api";
import type { Booking } from "../lib/types";

export function TicketPage({ byPnr = false }: { byPnr?: boolean }) {
  const { id, pnr } = useParams();
  const [b, setB] = useState<Booking | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const url = byPnr ? `/api/bookings/pnr/${pnr}` : `/api/bookings/${id}`;

  useEffect(() => {
    let stop = false;
    let loaded = false;
    // Background refreshes that fail keep showing the last good ticket; only a failed first load is an error.
    const load = () => api<Booking>(url)
      .then((x) => { loaded = true; if (!stop) setB(x); })
      .catch((e) => { if (!loaded && !stop) setError(e.message); });
    load();
    // RAC/WL tickets move as other passengers cancel: keep the status fresh.
    const t = setInterval(load, 10000);
    return () => { stop = true; clearInterval(t); };
  }, [url]);

  if (error) return <div className="alert error">{error}</div>;
  if (!b) return <div className="skeleton tall" />;

  const cancel = async () => {
    setConfirming(false);
    setActionError(null);
    try {
      setB(await post<Booking>(`/api/bookings/${b.id}/cancel`));
    } catch (e) {
      setActionError((e as Error).message); // keep the ticket on screen
    }
  };
  const departed = new Date(b.departureTime).getTime() < Date.now();
  const cancellable = (b.status === "CONFIRMED" || b.status === "PENDING_PAYMENT") && !departed;

  return (
    <div className="narrow">
      {actionError && <div className="alert error" role="alert">Cancellation failed: {actionError}</div>}
      <article className={`ticket status-${b.status.toLowerCase()}`}>
        <header>
          <div><span className="muted small">PNR</span><h2 className="pnr">{b.pnr}</h2></div>
          <StatusBadge status={ticketLabel(b)} />
        </header>
        <h3>{b.trainName} <span className="muted">#{b.trainNumber}</span></h3>
        <div className="timeline">
          <div><strong>{time(b.departureTime)}</strong><span>{b.fromStation} · {date(b.departureTime)}</span></div>
          <div className="line"><span>{CLASS_NAMES[b.coachType] ?? b.coachType}</span></div>
          <div className="right"><strong>{time(b.arrivalTime)}</strong><span>{b.toStation} · {date(b.arrivalTime)}</span></div>
        </div>
        <table className="table">
          <thead><tr><th>#</th><th>Passenger</th><th>Booking status</th><th>Current status</th></tr></thead>
          <tbody>
            {b.passengers.map((p, i) => (
              <tr key={i}>
                <td>{i + 1}</td>
                <td>{p.name}<small className="muted"> · {p.age}{p.gender}</small></td>
                <td className="mono">{p.bookingStatus ?? "—"}</td>
                <td><StatusBadge status={p.currentStatus} /></td>
              </tr>
            ))}
          </tbody>
        </table>
        <footer>
          <div><span className="muted small">Fare</span><strong>{inr(b.totalAmount)}</strong></div>
          {b.refundAmount > 0 && <div><span className="muted small">Refund ({b.refundStatus.toLowerCase()})</span><strong>{inr(b.refundAmount)}</strong></div>}
          {b.statusReason && <div><span className="muted small">Note</span><span>{b.statusReason}</span></div>}
        </footer>
        <div className="perforation" aria-hidden />
        <div className="row">
          {b.status === "PENDING_PAYMENT" && <Link className="btn primary" to={`/bookings/${b.id}/pay`}>Complete payment</Link>}
          {cancellable && <button className="btn danger ghost" onClick={() => setConfirming(true)}>Cancel booking</button>}
          <button className="btn ghost" onClick={() => window.print()}>Print</button>
        </div>
      </article>

      {confirming && (
        <div className="modal-backdrop" role="dialog" aria-modal aria-labelledby="cx">
          <div className="modal">
            <h3 id="cx">Cancel PNR {b.pnr}?</h3>
            <p className="muted">Refund policy: 90% if more than 48h before departure, 50% within 48h, 25% within 12h, none within 4h. Waitlisted passengers already refunded are not charged again.</p>
            <div className="row">
              <button className="btn danger" onClick={cancel}>Yes, cancel</button>
              <button className="btn ghost" onClick={() => setConfirming(false)}>Keep ticket</button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

/** A paid booking whose passengers are all still queued is not "confirmed" from the traveller's point of view. */
function ticketLabel(b: Booking): string {
  if (b.status !== "CONFIRMED") return b.status;
  const s = b.passengers.filter((p) => p.status !== "DROPPED").map((p) => p.status);
  if (s.length && s.every((x) => x === "WL")) return "WL (paid)";
  if (s.length && s.every((x) => x !== "CNF")) return "RAC (paid)";
  if (s.some((x) => x !== "CNF")) return "PARTIALLY CONFIRMED";
  return "CONFIRMED";
}
