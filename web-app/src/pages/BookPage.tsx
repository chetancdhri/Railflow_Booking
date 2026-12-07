import { useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useParams, useSearchParams } from "react-router-dom";
import { SeatMap } from "../components/SeatMap";
import { StatusBadge } from "../components/StatusBadge";
import { useAuth } from "../components/useAuth";
import { ApiError, CLASS_NAMES, date, inr, post, time } from "../lib/api";
import type { Availability, Booking } from "../lib/types";

interface Pax { name: string; age: string; gender: "M" | "F" | "O" }
const blank = (): Pax => ({ name: "", age: "", gender: "M" });

export function BookPage() {
  const { runId } = useParams();
  const [params, setParams] = useSearchParams();
  const from = params.get("from")!, to = params.get("to")!;
  const navigate = useNavigate();
  const user = useAuth();

  const [avail, setAvail] = useState<Availability | null>(null);
  const [live, setLive] = useState(false);
  const [cls, setCls] = useState(params.get("cls") ?? "");
  const [pax, setPax] = useState<Pax[]>([user ? { name: user.fullName, age: "", gender: "M" } : blank()]);
  const [seats, setSeats] = useState<string[]>([]);
  const [allowWaitlist, setAllowWaitlist] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const idemKey = useRef(crypto.randomUUID());   // one key per booking attempt: retries never double-book

  // Live availability over Server-Sent Events: every hold, payment or cancellation by anyone repaints the map.
  useEffect(() => {
    const es = new EventSource(`/api/availability/runs/${runId}/stream?from=${from}&to=${to}`);
    es.addEventListener("availability", (e) => {
      const a = JSON.parse((e as MessageEvent).data) as Availability;
      setAvail(a);
      setLive(true);
    });
    es.onerror = () => setLive(false);
    return () => es.close();
  }, [runId, from, to]);

  useEffect(() => {
    if (avail && !cls && avail.classes.length) setCls(avail.classes[0].coachType);
  }, [avail, cls]);

  const klass = avail?.classes.find((c) => c.coachType === cls);
  const coaches = useMemo(() => avail?.seatMap?.filter((c) => c.coachType === cls) ?? [], [avail, cls]);

  // A seat someone else just grabbed disappears from the selection.
  useEffect(() => {
    const free = new Set(coaches.flatMap((c) => c.seats.filter((s) => s.status === "AVAILABLE").map((s) => s.seat)));
    setSeats((sel) => sel.filter((s) => free.has(s)));
  }, [coaches]);

  const switchClass = (c: string) => {
    setCls(c);
    setSeats([]);
    params.set("cls", c);
    setParams(params, { replace: true });
  };
  const toggle = (seat: string) => setSeats((s) => (s.includes(seat) ? s.filter((x) => x !== seat) : [...s, seat]));
  const update = (i: number, p: Partial<Pax>) => setPax((all) => all.map((x, j) => (j === i ? { ...x, ...p } : x)));

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!user) return navigate(`/login?next=${encodeURIComponent(location.pathname + location.search)}`);
    if (seats.length > 0 && seats.length !== pax.length) return setError(`Select ${pax.length} seat(s) or clear the selection for auto-allocation`);
    setBusy(true);
    setError(null);
    try {
      const b = await post<Booking>("/api/bookings", {
        trainRunId: Number(runId), fromStation: from, toStation: to, coachType: cls,
        passengers: pax.map((p) => ({ name: p.name.trim(), age: Number(p.age), gender: p.gender })),
        seats: seats.length ? seats : null, allowWaitlist,
      }, { idempotencyKey: idemKey.current });
      navigate(`/bookings/${b.id}/pay`);
    } catch (err) {
      idemKey.current = crypto.randomUUID();
      const e2 = err as ApiError;
      setError(e2.fieldErrors ? Object.entries(e2.fieldErrors).map(([k, v]) => `${k} ${v}`).join("; ") : e2.message);
    } finally {
      setBusy(false);
    }
  };

  if (!avail) return <div className="skeleton tall" aria-busy />;

  const total = (klass?.fare ?? 0) * pax.length;
  const full = klass ? klass.available < pax.length : false;
  return (
    <div className="book-layout">
      <section className="panel">
        <div className="panel-head">
          <div>
            <h2>{avail.trainName} <span className="muted">#{avail.trainNumber}</span></h2>
            <p className="muted">{avail.fromStation} → {avail.toStation} · {date(avail.departureTime)} · departs {time(avail.departureTime)}</p>
          </div>
          <span className={`live ${live ? "on" : ""}`} title="Live updates over Server-Sent Events">{live ? "● LIVE" : "○ connecting"}</span>
        </div>
        {avail.runStatus === "CANCELLED" && <div className="alert error">This train run is cancelled.</div>}
        <div className="class-tabs" role="tablist">
          {avail.classes.map((c) => (
            <button key={c.coachType} role="tab" aria-selected={c.coachType === cls} className={c.coachType === cls ? "active" : ""} onClick={() => switchClass(c.coachType)}>
              <strong>{c.coachType}</strong><small>{inr(c.fare)}</small><StatusBadge status={c.status} />
            </button>
          ))}
        </div>
        {klass && (
          <p className="muted small">
            {CLASS_NAMES[cls]} · {klass.available} of {klass.totalSeats} free · {klass.held} being booked · RAC slots left {klass.racAvailable} · {klass.waitlisted} waitlisted
          </p>
        )}
        <SeatMap coaches={coaches} selected={seats} max={pax.length} onToggle={toggle} />
      </section>

      <form className="panel sticky" onSubmit={submit}>
        <h3>Passengers</h3>
        {pax.map((p, i) => (
          <fieldset key={i} className="pax">
            <legend>Passenger {i + 1}{seats[i] ? ` · ${seats[i]}` : ""}</legend>
            <input aria-label="Name" placeholder="Full name" required maxLength={100} value={p.name} onChange={(e) => update(i, { name: e.target.value })} />
            <input aria-label="Age" placeholder="Age" type="number" min={1} max={120} required value={p.age} onChange={(e) => update(i, { age: e.target.value })} />
            <select aria-label="Gender" value={p.gender} onChange={(e) => update(i, { gender: e.target.value as Pax["gender"] })}>
              <option value="M">Male</option><option value="F">Female</option><option value="O">Other</option>
            </select>
            {pax.length > 1 && <button type="button" className="icon" aria-label="Remove passenger" onClick={() => { setPax(pax.filter((_, j) => j !== i)); setSeats([]); }}>✕</button>}
          </fieldset>
        ))}
        {pax.length < 6 && <button type="button" className="btn ghost" onClick={() => setPax([...pax, blank()])}>+ Add passenger</button>}

        {full && (
          <label className="check">
            <input type="checkbox" checked={allowWaitlist} onChange={(e) => setAllowWaitlist(e.target.checked)} />
            <span>Not enough confirmed berths — book <strong>{klass?.status.replace("-", " ")}</strong> and upgrade automatically on cancellations</span>
          </label>
        )}
        <p className="muted small">{seats.length ? `${seats.length}/${pax.length} seats picked` : "No seats picked: we'll allocate the best berths together."}</p>
        <div className="total"><span>Total fare</span><strong>{inr(total)}</strong></div>
        {error && <div className="alert error" role="alert">{error}</div>}
        <button className="btn primary big" disabled={busy || !klass || klass.status === "REGRET" || avail.runStatus === "CANCELLED"}>
          {busy ? "Holding seats…" : user ? "Hold seats & continue" : "Log in to book"}
        </button>
        <p className="muted small">Seats are held for 10 minutes while you pay.</p>
      </form>
    </div>
  );
}
