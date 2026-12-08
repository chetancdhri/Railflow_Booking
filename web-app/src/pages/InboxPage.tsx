import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { api, post } from "../lib/api";
import type { Notification, Page } from "../lib/types";

export function InboxPage({ onRead }: { onRead: () => void }) {
  const [items, setItems] = useState<Notification[] | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    api<Page<Notification>>("/api/notifications?size=50").then((p) => setItems(p.content)).catch((e: Error) => setError(e.message));
  }, []);
  const read = async (n: Notification) => {
    setOpen(open === n.id ? null : n.id);
    if (!n.readAt) {
      // Mark read optimistically; a failed call just leaves it unread on the server, so roll back.
      setItems((all) => all!.map((x) => (x.id === n.id ? { ...x, readAt: new Date().toISOString() } : x)));
      try {
        await post(`/api/notifications/${n.id}/read`);
        onRead();
      } catch {
        setItems((all) => all!.map((x) => (x.id === n.id ? { ...x, readAt: undefined } : x)));
      }
    }
  };
  if (error) return <div className="alert error" role="alert">Could not load your inbox: {error}</div>;
  if (!items) return <div className="skeleton tall" />;
  return (
    <section className="narrow">
      <h2>Inbox</h2>
      {items.length === 0 && <p className="muted">Nothing yet. Booking updates, refunds and delay alerts appear here and by email.</p>}
      <ul className="inbox">
        {items.map((n) => (
          <li key={n.id} className={n.readAt ? "" : "unread"}>
            <button onClick={() => read(n)} aria-expanded={open === n.id}>
              <strong>{n.subject}</strong>
              <span className="muted small">{new Date(n.createdAt).toLocaleString("en-IN")}</span>
            </button>
            {open === n.id && (
              <div className="body">
                <pre>{n.body}</pre>
                {n.bookingId && <Link to={`/bookings/${n.bookingId}`}>View booking →</Link>}
              </div>
            )}
          </li>
        ))}
      </ul>
    </section>
  );
}
