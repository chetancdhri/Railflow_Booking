import { useState } from "react";
import { useNavigate } from "react-router-dom";

export function PnrPage() {
  const [pnr, setPnr] = useState("");
  const navigate = useNavigate();
  return (
    <div className="narrow">
      <form className="panel" onSubmit={(e) => { e.preventDefault(); navigate(`/pnr/${pnr.trim()}`); }}>
        <h2>PNR status</h2>
        <p className="muted">Check the live status of a ticket, including RAC and waitlist positions.</p>
        <div className="row">
          <input aria-label="PNR number" placeholder="10-digit PNR" inputMode="numeric" pattern="[0-9]{10}" required value={pnr} onChange={(e) => setPnr(e.target.value)} />
          <button className="btn primary">Check</button>
        </div>
      </form>
    </div>
  );
}
