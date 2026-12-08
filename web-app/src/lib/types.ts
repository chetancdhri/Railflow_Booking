export interface Station { id: number; code: string; name: string; city: string }

export interface SearchClass { coachType: string; label: string; fare: number; totalSeats: number }
export interface TrainResult {
  /** null for a real train whose run has not been opened for booking yet */
  runId: number | null; source?: "RAILFLOW" | "RAILRADAR"; trainNumber: string; trainName: string; trainType: string; runDate: string;
  status: string; delayMinutes: number; from: Station; to: Station;
  departureTime: string; arrivalTime: string; durationMinutes: number; distanceKm: number;
  classes: SearchClass[];
}

export interface ClassAvailability {
  coachType: string; fare: number; totalSeats: number; available: number; held: number; booked: number;
  racAvailable: number; waitlisted: number; status: string;
}
export interface SeatStatus { seat: string; status: "AVAILABLE" | "HELD" | "BOOKED" | "RAC" }
export interface CoachMap { coachCode: string; coachType: string; seats: SeatStatus[] }
export interface Availability {
  runId: number; trainNumber: string; trainName: string; runStatus: string; fromStation: string; toStation: string;
  departureTime: string; classes: ClassAvailability[]; seatMap?: CoachMap[]; generatedAt: string;
}

export interface Passenger {
  name: string; age: number; gender: string; seat: string | null; status: "CNF" | "RAC" | "WL" | "DROPPED";
  currentStatus: string; bookingStatus: string | null;
}
export interface Booking {
  id: string; pnr: string; status: string; statusReason?: string; trainRunId: number; trainNumber: string;
  trainName: string; journeyDate: string; departureTime: string; arrivalTime: string; fromStation: string;
  toStation: string; coachType: string; passengers: Passenger[]; totalAmount: number; refundAmount: number;
  refundStatus: string; holdExpiresAt?: string; createdAt: string;
}

export interface Page<T> { content: T[]; totalElements: number; totalPages: number; number: number }

export interface User { id: string; email: string; fullName: string; phone?: string; role: string }
export interface TokenResponse { accessToken: string; refreshToken: string; expiresIn: number; user: User }

export interface PaymentOrder {
  paymentId: string; bookingId: string; provider: string; providerKey: string; orderId: string;
  amount: number; currency: string; expiresAt: string;
}
export interface Payment {
  id: string; bookingId: string; status: string; amount: number; refundedAmount: number; failureReason?: string;
}
export interface Notification {
  id: string; type: string; subject: string; body: string; bookingId?: string; readAt?: string; createdAt: string;
}
export interface ApiErrorBody { status: number; code: string; message: string; fieldErrors?: Record<string, string> }

/** Live data from RailRadar with its age. */
export interface LiveData<T> { data: T; asOf: string; stale: boolean; provider: string; notice?: string | null }
export type LiveDataState = "FRESH" | "STALE" | "UNAVAILABLE" | "DISABLED";

export interface LiveStop {
  sequence: number; stationCode: string; stationName: string; halt: boolean; status: string; platform?: string;
  scheduledArrival?: string; scheduledDeparture?: string; actualArrival?: string; actualDeparture?: string;
  delayArrival?: number; delayDeparture?: number; provenance?: string;
}
export interface LiveStatus {
  trainNumber: string; trainName: string; startDate: string; lastUpdatedAt?: string; status: string; live: boolean;
  trackingMode?: string; delayMinutes?: number;
  currentLocation?: { stationCode: string; stationName: string; status: string; distanceFromOriginKm?: number; speedKmh?: number };
  nextHalt?: { stationCode: string; stationName: string };
  route: LiveStop[]; exceptions: unknown[];
}
export interface BoardTrain {
  train: { number: string; name: string; type: string; source: string; destination: string };
  stop: { arrival: string | null; departure: string | null; day: number; platform?: string; isHalt: boolean };
  live: { type: string; startDate: string; expectedArrivalTime?: string; expectedDepartureTime?: string; delayMinutes?: number; departedAt?: string };
}
export interface StationBoard {
  station: { code: string; name: string; city?: string }; window: { from: string; to: string }; count: number;
  trains: BoardTrain[];
}
export interface IrctcPassenger {
  passengerNumber: number; bookingStatus: string; currentStatus: string; coach?: string; berthNumber?: number;
  berthCode?: string; isConfirmed: boolean; isRAC: boolean; isWaitlisted: boolean; isCancelled: boolean;
}
export interface IrctcPnr {
  pnrNumber: string;
  train: { number: string; name: string; boardingPoint?: { code: string; name: string }; reservationUpto?: { code: string; name: string } };
  journey: { date: string; class: string; quota: string; bookingFare?: string };
  charting: { isPrepared: boolean; status: string };
  passengers: IrctcPassenger[];
}
