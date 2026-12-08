import { useCallback, useEffect, useState } from "react";
import { Link, NavLink, Navigate, Route, Routes, useLocation } from "react-router-dom";
import { useAuth } from "./components/useAuth";
import { api, auth } from "./lib/api";
import { AuthPage } from "./pages/AuthPage";
import { BookPage } from "./pages/BookPage";
import { CheckoutPage } from "./pages/CheckoutPage";
import { InboxPage } from "./pages/InboxPage";
import { LiveStatusPage } from "./pages/LiveStatusPage";
import { StationBoardPage } from "./pages/StationBoardPage";
import { PnrPage } from "./pages/PnrPage";
import { SearchPage } from "./pages/SearchPage";
import { TicketPage } from "./pages/TicketPage";
import { TripsPage } from "./pages/TripsPage";

function RequireAuth({ children }: { children: JSX.Element }) {
  const user = useAuth();
  const loc = useLocation();
  return user ? children : <Navigate to={`/login?next=${encodeURIComponent(loc.pathname + loc.search)}`} replace />;
}

export function App() {
  const user = useAuth();
  const [unread, setUnread] = useState(0);
  const loc = useLocation();
  const refreshUnread = useCallback(() => {
    if (auth.user()) api<{ unread: number }>("/api/notifications/unread-count").then((r) => setUnread(r.unread)).catch(() => {});
  }, []);
  useEffect(() => {
    refreshUnread();
    const t = setInterval(refreshUnread, 30000);
    return () => clearInterval(t);
  }, [user, loc.pathname, refreshUnread]);

  return (
    <>
      <a className="skip" href="#main">Skip to content</a>
      <header className="topbar">
        <Link to="/" className="brand" aria-label="RailFlow home">
          <svg viewBox="0 0 32 32" width="28" height="28" aria-hidden><rect width="32" height="32" rx="8" fill="currentColor" /><path d="M9 21h14M11 24l-2 3M21 24l2 3M10 8h12a2 2 0 012 2v9a2 2 0 01-2 2H10a2 2 0 01-2-2v-9a2 2 0 012-2zM8 14h16" stroke="#fff" strokeWidth="2" fill="none" strokeLinecap="round" /></svg>
          RailFlow
        </Link>
        <nav>
          <NavLink to="/" end>Book</NavLink>
          <NavLink to="/live">Live status</NavLink>
          <NavLink to="/board">Stations</NavLink>
          <NavLink to="/pnr">PNR status</NavLink>
          {user && <NavLink to="/bookings">My trips</NavLink>}
          {user && <NavLink to="/inbox">Inbox{unread > 0 && <span className="count" aria-label={`${unread} unread`}>{unread}</span>}</NavLink>}
        </nav>
        <div className="account">
          {user ? (
            <>
              <span className="muted small">{user.fullName}</span>
              <button className="btn ghost small" onClick={() => auth.logout()}>Log out</button>
            </>
          ) : (
            <>
              <Link className="btn ghost small" to="/login">Log in</Link>
              <Link className="btn primary small" to="/register">Sign up</Link>
            </>
          )}
        </div>
      </header>
      <main id="main">
        <Routes>
          <Route path="/" element={<SearchPage />} />
          <Route path="/book/:runId" element={<BookPage />} />
          <Route path="/login" element={<AuthPage mode="login" />} />
          <Route path="/register" element={<AuthPage mode="register" />} />
          <Route path="/pnr" element={<PnrPage />} />
          <Route path="/live" element={<RequireAuth><LiveStatusPage /></RequireAuth>} />
          <Route path="/live/:number" element={<RequireAuth><LiveStatusPage /></RequireAuth>} />
          <Route path="/board" element={<RequireAuth><StationBoardPage /></RequireAuth>} />
          <Route path="/board/:code" element={<RequireAuth><StationBoardPage /></RequireAuth>} />
          <Route path="/pnr/:pnr" element={<RequireAuth><TicketPage byPnr /></RequireAuth>} />
          <Route path="/bookings" element={<RequireAuth><TripsPage /></RequireAuth>} />
          <Route path="/bookings/:id" element={<RequireAuth><TicketPage /></RequireAuth>} />
          <Route path="/bookings/:id/pay" element={<RequireAuth><CheckoutPage /></RequireAuth>} />
          <Route path="/inbox" element={<RequireAuth><InboxPage onRead={refreshUnread} /></RequireAuth>} />
          <Route path="*" element={<p className="narrow">Page not found. <Link to="/">Go home</Link></p>} />
        </Routes>
      </main>
      <footer className="foot muted small">RailFlow · distributed railway reservations · real timetables & live running status by RailRadar · demo payments</footer>
    </>
  );
}
