/** Availability ("AVAILABLE-12", "RAC-3", "WL-7", "REGRET") and passenger status ("CNF B1-12", "RAC 2 (B3-7A)", "WL 4"). */
export function StatusBadge({ status }: { status: string }) {
  const kind = status.startsWith("AVAILABLE") || status.startsWith("CNF") ? "ok"
    : status.startsWith("RAC") ? "rac"
    : status.startsWith("WL") ? "wl"
    : status === "PENDING_PAYMENT" || status.startsWith("PARTIALLY") ? "rac"
    : status === "CONFIRMED" ? "ok"
    : "bad";
  const text = status.startsWith("AVAILABLE-") ? `AVL ${status.slice(10)}` : status.replace("_", " ");
  return <span className={`badge badge-${kind}`}>{text}</span>;
}
