import { useCallback, useEffect, useState } from "react";
import { useNavigate, useParams } from "react-router-dom";
import { Countdown } from "../components/Countdown";
import { StatusBadge } from "../components/StatusBadge";
import { api, ApiError, inr, post } from "../lib/api";
import type { Booking, Payment, PaymentOrder } from "../lib/types";

declare global {
  interface Window { Razorpay?: new (opts: Record<string, unknown>) => { open(): void } }
}

const loadRazorpay = () => new Promise<void>((resolve, reject) => {
  if (window.Razorpay) return resolve();
  const s = document.createElement("script");
  s.src = "https://checkout.razorpay.com/v1/checkout.js";
  s.onload = () => resolve();
  s.onerror = () => reject(new Error("Could not load the payment window"));
  document.body.appendChild(s);
});

export function CheckoutPage() {
  const { id } = useParams();
  const navigate = useNavigate();
  const [b, setB] = useState<Booking | null>(null);
  const [sandbox, setSandbox] = useState(false);
  const [stage, setStage] = useState<"idle" | "paying" | "confirming">("idle");
  const [error, setError] = useState<string | null>(null);
  const [expired, setExpired] = useState(false);

  useEffect(() => { api<Booking>(`/api/bookings/${id}`).then(setB).catch((e) => setError(e.message)); }, [id]);
  const onExpire = useCallback(() => setExpired(true), []);

  // Payment confirmation is asynchronous (payment-service -> Kafka -> booking-service): poll until it lands.
  const awaitConfirmation = async () => {
    setStage("confirming");
    for (let i = 0; i < 40; i++) {
      try {
        const cur = await api<Booking>(`/api/bookings/${id}`);
        if (cur.status !== "PENDING_PAYMENT") return navigate(`/bookings/${id}`, { replace: true });
      } catch {
        /* a blip while polling is not a payment failure: keep waiting */
      }
      await new Promise((r) => setTimeout(r, 750));
    }
    navigate(`/bookings/${id}`);
  };

  /**
   * The payment record is created asynchronously (booking-service -> Kafka -> payment-service), so a very quick
   * click can arrive before it exists. Retry that one case briefly instead of showing an error.
   */
  const whenPaymentReady = async <T,>(call: () => Promise<T>): Promise<T> => {
    for (let attempt = 0; ; attempt++) {
      try {
        return await call();
      } catch (e) {
        if (!(e instanceof ApiError) || e.code !== "PAYMENT_NOT_READY" || attempt >= 10) throw e;
        await new Promise((r) => setTimeout(r, 500));
      }
    }
  };

  const pay = async () => {
    setError(null);
    setStage("paying");
    try {
      const order = await whenPaymentReady(() => post<PaymentOrder>(`/api/payments/${id}/initiate`));
      if (order.provider === "MOCK") {
        setSandbox(true);
        return;
      }
      await loadRazorpay();
      new window.Razorpay!({
        key: order.providerKey, order_id: order.orderId, amount: Math.round(order.amount * 100), currency: order.currency,
        name: "RailFlow", description: `PNR ${b?.pnr}`,
        handler: async (r: { razorpay_order_id: string; razorpay_payment_id: string; razorpay_signature: string }) => {
          try {
            await post<Payment>("/api/payments/verify", { bookingId: id, orderId: r.razorpay_order_id,
              providerPaymentId: r.razorpay_payment_id, signature: r.razorpay_signature });
          } catch (e) {
            // The provider's webhook still confirms a genuine payment even if this browser call failed.
            setError(`${(e as Error).message}. If money was debited, the booking confirms automatically within a minute.`);
          }
          await awaitConfirmation();
        },
        modal: { ondismiss: () => setStage("idle") },
      }).open();
    } catch (e) {
      setError((e as Error).message);
      setStage("idle");
    }
  };

  const simulate = async (outcome: "success" | "failure") => {
    setSandbox(false);
    try {
      const p = await whenPaymentReady(() => post<Payment>(`/api/payments/${id}/simulate?outcome=${outcome}`));
      if (p.status === "SUCCEEDED") return await awaitConfirmation();
      setError(`Payment ${p.status.toLowerCase()}${p.failureReason ? `: ${p.failureReason}` : ""}. Your seats are still held — try again.`);
    } catch (e) {
      setError((e as Error).message);
    }
    setStage("idle");
  };

  if (!b) return error ? <div className="alert error">{error}</div> : <div className="skeleton tall" />;
  if (b.status !== "PENDING_PAYMENT") {
    navigate(`/bookings/${b.id}`, { replace: true });
    return null;
  }
  const queued = b.passengers.filter((p) => p.status !== "CNF").length;
  return (
    <div className="narrow">
      <section className="panel">
        <div className="panel-head">
          <div>
            <h2>Complete payment</h2>
            <p className="muted">PNR {b.pnr} · {b.trainName} · {b.fromStation} → {b.toStation}</p>
          </div>
          {b.holdExpiresAt && !expired && <div className="hold">Seats held for <Countdown until={b.holdExpiresAt} onExpire={onExpire} /></div>}
        </div>
        <table className="table">
          <thead><tr><th>Passenger</th><th>Age</th><th>Status</th></tr></thead>
          <tbody>
            {b.passengers.map((p, i) => <tr key={i}><td>{p.name}</td><td>{p.age}</td><td><StatusBadge status={p.currentStatus} /></td></tr>)}
          </tbody>
        </table>
        {queued > 0 && <div className="alert info">{queued} passenger(s) will be RAC/waitlisted. You'll be upgraded automatically if berths free up, and refunded if still waitlisted when the chart is prepared.</div>}
        <div className="total"><span>Amount payable</span><strong>{inr(b.totalAmount)}</strong></div>
        {expired && <div className="alert error">The hold expired. If a payment still goes through, the booking is confirmed when the seats are free, or refunded in full.</div>}
        {error && <div className="alert error" role="alert">{error}</div>}
        <button className="btn primary big" onClick={pay} disabled={stage !== "idle"}>
          {stage === "confirming" ? "Confirming your ticket…" : stage === "paying" ? "Opening payment…" : `Pay ${inr(b.totalAmount)}`}
        </button>
      </section>

      {sandbox && (
        <div className="modal-backdrop" role="dialog" aria-modal aria-labelledby="sbx">
          <div className="modal">
            <h3 id="sbx">Sandbox payment</h3>
            <p className="muted">The platform runs with the mock payment provider. Choose the outcome; the HMAC-signed callback is generated server-side exactly as a real gateway would.</p>
            <div className="row">
              <button className="btn primary" onClick={() => simulate("success")}>Pay {inr(b.totalAmount)}</button>
              <button className="btn danger" onClick={() => simulate("failure")}>Simulate failure</button>
            </div>
            <button className="btn ghost" onClick={() => { setSandbox(false); setStage("idle"); }}>Cancel</button>
          </div>
        </div>
      )}
    </div>
  );
}
