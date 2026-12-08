import { useCallback, useEffect, useRef, useState } from "react";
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
import { TrainInfoPage } from "./pages/TrainInfoPage";
import { FaresPage } from "./pages/FaresPage";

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

  // Motion: the top bar gains a shadow once the page scrolls, and a thin progress bar sweeps across on every navigation.
  const [scrolled, setScrolled] = useState(false);
  useEffect(() => {
    const onScroll = () => setScrolled(window.scrollY > 4);
    onScroll();
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => window.removeEventListener("scroll", onScroll);
  }, []);
  const [navs, setNavs] = useState(0);
  const first = useRef(true);
  useEffect(() => {
    if (first.current) { first.current = false; return; }
    setNavs((n) => n + 1);
  }, [loc.pathname]);
  // Re-run the page entrance only when the section changes (/live -> /live/12951 keeps the page and its state).
  const section = loc.pathname.split("/")[1] ?? "";

  return (
    <>
      <a className="skip" href="#main">Skip to content</a>
      {navs > 0 && <div key={navs} className="route-bar" aria-hidden />}
      <header className={`topbar${scrolled ? " scrolled" : ""}`}>
        <Link to="/" className="brand" aria-label="RailFlow home">
          <svg viewBox="0 0 32 32" width="30" height="30" aria-hidden><rect width="32" height="32" rx="9" fill="currentColor" /><path d="M9 21h14M11 24l-2 3M21 24l2 3M10 8h12a2 2 0 012 2v9a2 2 0 01-2 2H10a2 2 0 01-2-2v-9a2 2 0 012-2zM8 14h16" stroke="#fff" strokeWidth="2" fill="none" strokeLinecap="round" /></svg>
          RailFlow
        </Link>
        <nav aria-label="Main">
          <NavLink to="/" end>Book tickets</NavLink>
          <NavLink to="/live">Live status</NavLink>
          <NavLink to="/board">Station board</NavLink>
          <NavLink to="/trains">Train info</NavLink>
          <NavLink to="/fares">Fares</NavLink>
          <NavLink to="/pnr">PNR status</NavLink>
          {user && <NavLink to="/bookings">My trips</NavLink>}
          {user && <NavLink to="/inbox">Inbox{unread > 0 && <span className="count" aria-label={`${unread} unread`}>{unread}</span>}</NavLink>}
        </nav>
        <div className="account">
          {user ? (
            <>
              <span className="avatar" aria-hidden>{initials(user.fullName)}</span>
              <span className="who small"><b>{user.fullName}</b><small>{user.email}</small></span>
              <button className="btn ghost small" onClick={() => auth.logout()}>Sign out</button>
            </>
          ) : (
            <>
              <Link className="btn ghost small" to="/login">Sign in</Link>
              <Link className="btn primary small" to="/register">Create account</Link>
            </>
          )}
        </div>
      </header>
      <main id="main">
        <div className="page" key={section}>
        <Routes>
          <Route path="/" element={<SearchPage />} />
          <Route path="/book/:runId" element={<BookPage />} />
          <Route path="/login" element={<AuthPage mode="login" />} />
          <Route path="/register" element={<AuthPage mode="register" />} />
          <Route path="/trains" element={<RequireAuth><TrainInfoPage /></RequireAuth>} />
          <Route path="/trains/:number" element={<RequireAuth><TrainInfoPage /></RequireAuth>} />
          <Route path="/fares" element={<RequireAuth><FaresPage /></RequireAuth>} />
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
          <Route path="*" element={<div className="narrow empty"><strong>Page not found</strong><Link to="/">Back to search</Link></div>} />
        </Routes>
        </div>
      </main>
      <footer className="foot">
        <div className="cols">
          <div>
            <strong>RailFlow</strong>
            Distributed railway reservations: atomic seat holds, RAC and waitlist with automatic upgrades, instant refunds.
          </div>
          <div><strong>Travel</strong><Link to="/">Book tickets</Link><Link to="/pnr">PNR status</Link><Link to="/bookings">My trips</Link></div>
          <div><strong>Live data</strong><Link to="/live">Running status</Link><Link to="/board">Station board</Link><Link to="/trains">Train info</Link><Link to="/fares">Fares</Link></div>
          <div><strong>Account</strong>{user ? <><Link to="/inbox">Inbox</Link><a href="#" onClick={(e) => { e.preventDefault(); auth.logout(); }}>Sign out</a></> : <><Link to="/login">Sign in</Link><Link to="/register">Create account</Link></>}</div>
        </div>
        <div className="legal">Real timetables, live running status, fares and PNR data by RailCore, an independent service not affiliated with IRCTC or Indian Railways. Payments on this site are simulated.</div>
      </footer>
    </>
  );
}

function initials(name: string) {
  return name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]!.toUpperCase()).join("") || "?";
}
