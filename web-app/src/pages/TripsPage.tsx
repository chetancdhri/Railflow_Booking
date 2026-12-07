import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { StatusBadge } from "../components/StatusBadge";
import { api, date, inr, time } from "../lib/api";
import type { Booking, Page } from "../lib/types";

export function TripsPage() {
  const [page, setPage] = useState(0);
  const [data, setData] = useState<Page<Booking> | null>(null);
  useEffect(() => { api<Page<Booking>>(`/api/bookings?page=${page}&size=10`).then(setData); }, [page]);
  if (!data) return <div className="skeleton tall" />;
  return (
    <section>
      <h2>My trips</h2>
      {data.content.length === 0 && <p className="muted">No bookings yet. <Link to="/">Search trains</Link></p>}
      <div className="trip-list">
        {data.content.map((b) => (
          <Link key={b.id} to={b.status === "PENDING_PAYMENT" ? `/bookings/${b.id}/pay` : `/bookings/${b.id}`} className="trip">
            <div><strong>{b.fromStation} → {b.toStation}</strong><span className="muted">{b.trainName} · {date(b.departureTime)} {time(b.departureTime)}</span></div>
            <div className="mono muted">PNR {b.pnr}</div>
            <div className="passengers">{b.passengers.map((p, i) => <StatusBadge key={i} status={p.currentStatus} />)}</div>
            <div className="right"><StatusBadge status={b.status} /><span className="muted small">{inr(b.totalAmount)}</span></div>
          </Link>
        ))}
      </div>
      {data.totalPages > 1 && (
        <div className="row pager">
          <button className="btn ghost" disabled={page === 0} onClick={() => setPage(page - 1)}>← Newer</button>
          <span className="muted">Page {page + 1} of {data.totalPages}</span>
          <button className="btn ghost" disabled={page + 1 >= data.totalPages} onClick={() => setPage(page + 1)}>Older →</button>
        </div>
      )}
    </section>
  );
}
