import type { CoachMap } from "../lib/types";

/** Mirrors booking-service SeatLayout: 8-berth bays (SL/AC3), 6-berth bays (AC2), 4-berth cabins (AC1), seats (CC). */
export function berthOf(coachType: string, n: number): string {
  switch (coachType) {
    case "SL": case "AC3": return ["LB", "MB", "UB", "LB", "MB", "UB", "SL", "SU"][(n - 1) % 8];
    case "AC2": return ["LB", "UB", "LB", "UB", "SL", "SU"][(n - 1) % 6];
    case "AC1": return ["LB", "UB"][(n - 1) % 2];
    default: return n % 5 === 1 || n % 5 === 0 ? "W" : "";
  }
}

interface Props {
  coaches: CoachMap[];
  selected: string[];
  max: number;
  onToggle: (seat: string) => void;
}

export function SeatMap({ coaches, selected, max, onToggle }: Props) {
  if (coaches.length === 0) return <p className="muted">No seat map for this class.</p>;
  return (
    <div className="seatmap">
      <div className="legend" aria-hidden>
        <span><i className="seat-dot available" /> Available</span>
        <span><i className="seat-dot selected" /> Selected</span>
        <span><i className="seat-dot held" /> Being booked</span>
        <span><i className="seat-dot booked" /> Booked</span>
        <span><i className="seat-dot rac" /> RAC quota</span>
      </div>
      {coaches.map((c) => (
        <section key={c.coachCode} className="coach" aria-label={`Coach ${c.coachCode}`}>
          <header><strong>{c.coachCode}</strong><span className="muted">{c.seats.filter((s) => s.status === "AVAILABLE").length} free</span></header>
          <div className={`berths type-${c.coachType}`}>
            {c.seats.map((s) => {
              const n = Number(s.seat.split("-")[1]);
              const isSel = selected.includes(s.seat);
              const free = s.status === "AVAILABLE";
              const disabled = !free || (!isSel && selected.length >= max);
              return (
                <button key={s.seat} type="button"
                        className={`seat ${isSel ? "selected" : s.status.toLowerCase()}`}
                        disabled={disabled && !isSel}
                        aria-pressed={isSel}
                        aria-label={`Seat ${s.seat} ${berthOf(c.coachType, n)} ${isSel ? "selected" : s.status.toLowerCase()}`}
                        onClick={() => onToggle(s.seat)}>
                  <span className="no">{n}</span>
                  <span className="berth">{berthOf(c.coachType, n)}</span>
                </button>
              );
            })}
          </div>
        </section>
      ))}
    </div>
  );
}
