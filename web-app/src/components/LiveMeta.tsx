import { ago } from "../lib/api";
import type { LiveData } from "../lib/types";

/** Age and provenance of live data: every live answer says how old it is and where it came from. */
export function LiveMeta({ d }: { d: LiveData<unknown> }) {
  return (
    <>
      <p className={`asof ${d.stale ? "stale" : ""}`}>
        {d.stale ? "Live source not answering — showing the copy from " : "Updated "}{ago(d.asOf)}
      </p>
      {d.notice && <p className="provider">{d.notice}</p>}
      <p className="provider">Data: {d.provider}, an independent service not affiliated with IRCTC or Indian Railways.</p>
    </>
  );
}

/** Explains the errors live endpoints can return in plain words. */
export function liveError(code: string, message: string) {
  switch (code) {
    case "RAILCORE_PLAN_UPGRADE_REQUIRED":
      return "This feature needs a higher RailCore plan than the one this RailFlow installation uses.";
    case "RAILCORE_BUDGET_EXHAUSTED":
      return "The allowance for live railway data is used up for now. RailFlow bookings still work.";
    case "RAILCORE_UNAVAILABLE":
      return "Live railway data is temporarily unavailable. Please try again shortly.";
    case "RAILCORE_TRAIN_NOT_FOUND": case "RAILCORE_NOT_FOUND":
      return "No train with that number was found.";
    case "RAILCORE_STATION_NOT_FOUND":
      return "No station with that code was found.";
    case "INVALID_TRAIN":
      return "Train numbers have 4 to 6 letters or digits, e.g. 12952.";
    case "RAILCORE_RATE_LIMITED":
      return "Live railway data is busy. Please try again in a minute.";
    case "RAILCORE_DISABLED":
      return "Live railway data is not configured on this installation.";
    default:
      return message;
  }
}
