export interface Station { id: number; code: string; name: string; city: string }

export interface SearchClass { coachType: string; label: string; fare: number; totalSeats: number }
export interface TrainResult {
  /** null for a real train whose run has not been opened for booking yet */
  runId: number | null; source?: "RAILFLOW" | "RAILCORE"; trainNumber: string; trainName: string; trainType: string; runDate: string;
  status: string; delayMinutes: number; from: Station; to: Station;
  departureTime: string; arrivalTime: string; durationMinutes: number; distanceKm: number;
  classes: SearchClass[];
  /** RailCore's per-class status and fare for a real train (summary; can be hours old) */
  liveClasses?: { classCode: string; status?: string | null; text?: string | null; fare?: number | null; updatedAt?: string | null }[];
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

/** Live data from RailCore with its age. */
export interface LiveData<T> { data: T; asOf: string; stale: boolean; provider: string; notice?: string | null }
export type LiveDataState = "FRESH" | "STALE" | "UNAVAILABLE" | "DISABLED";

/* ---- RailCore (ir.railcore.tech) shapes: snake_case, passed through by train-service ---- */
export interface RcLiveStop {
  sequence: number; station_code: string; station_name: string; stop_type: "ORIGIN" | "HALT" | "PASSING" | "DESTINATION";
  scheduled_arrival?: string; scheduled_departure?: string; eta?: string; etd?: string; timing_basis?: string;
  actual_arrival?: string; actual_departure?: string; delay_arrival_minutes?: number; delay_departure_minutes?: number;
  platform_number?: string; day?: number; distance_km?: number; is_stopping?: boolean;
  has_arrived?: boolean; has_departed?: boolean; travelled?: boolean;
}
export interface RcLiveStatus {
  train_number: string; train_name: string; journey_date: string; source_station_code: string; destination_station_code: string;
  train_type_label?: string; status: string; status_text?: string; current_station_code?: string; current_station_name?: string;
  next_station_code?: string; approaching_station_name?: string; progress_percent?: number; distance_covered_km?: number;
  total_distance_km?: number; speed_kmph?: number; speed_basis?: string; delay_minutes?: number; eta_destination_at?: string;
  last_reported_at?: string; confidence?: string;
  cancellation?: { status: string; fully_cancelled: boolean; message?: string };
  official_notice?: { reason?: string; message?: string };
  next_stop?: RcLiveStop; stations?: RcLiveStop[];
}
export interface RcBoardTrain {
  train_number: string; train_name: string; extended_train_name?: string; source_station_code?: string; destination_station_code?: string;
  source_station_name?: string; destination_station_name?: string; train_type?: string;
  scheduled_arrival?: string; scheduled_departure?: string; estimated_arrival?: string; estimated_departure?: string;
  platform_number?: string; platform_basis?: string; arrival_delay_minutes?: number; departure_delay_minutes?: number;
  start_date?: string; status: string; stop_type?: string; cancellation?: { status: string };
}
export interface RcStationBoard {
  station_code: string; window_hours: number; window: { from: string; to: string }; trains: RcBoardTrain[];
}
export interface RcScheduleStop {
  sequence: number; station_code: string; station_name: string; stop_type: string; arrival_time?: string; departure_time?: string;
  halt_minutes?: number; day?: number; distance_km?: number; platform_number?: string; is_stop?: boolean;
}
export interface RcSchedule {
  train_number: string; train_name: string; source_station_code: string; destination_station_code: string;
  running_days?: string[]; classes?: string[]; total_duration_minutes?: number; distance_km?: number; pantry?: boolean;
  rake_type?: string; stops: RcScheduleStop[];
}
export interface RcCoachSlot {
  sequence: number; coach_name: string; class_code: string; class_name?: string; coach_type: string;
  position_from_engine: number; is_locomotive: boolean;
}
export interface RcCoachPosition {
  train_number: string; train_name?: string; train_type?: string; rake_type?: string; total_coaches?: number; formation?: string;
  class_summary?: { class_code: string; class_name: string; coach_type: string; coaches: number }[];
  reversal_stations?: { station_code: string; station_name: string }[];
  coach_position: RcCoachSlot[];
}
export interface RcFareItem { class_code: string; fare: number; currency?: string }
export interface RcFareSearch {
  from_station_code: string; to_station_code: string; journey_date: string; quota: string;
  trains: { train_number: string; fares: RcFareItem[] }[];
}
export interface RcUnreservedFare { from_station_code: string; to_station_code: string; routes?: { route: string; fare: number }[] }
export interface RcAvailabilityDetail {
  class_code: string; status: string; availability_text?: string; available_count?: number | null; waitlist_count?: number | null;
  fare?: number | null; total_fare?: number | null; confirmation_probability?: unknown; last_updated_at?: string | null;
}
export interface RcAvailability { train_number: string; journey_date: string; quota: string; classes: RcAvailabilityDetail[] }
export interface RcPnrPassenger {
  passenger_number: number; booking_status?: string; current_status?: string; state?: string; coach?: string;
  berth_number?: number; berth_type?: string;
}
export interface RcStationRef { station_code?: string; station_name?: string }
export interface RcPnr {
  pnr_number: string; train_number?: string; train_name?: string; journey_date?: string; from_station?: RcStationRef;
  to_station?: RcStationRef; boarding_station?: RcStationRef; class_code?: string; quota?: string; chart_status?: string;
  passengers: RcPnrPassenger[]; boarding_time?: string; arrival_time?: string; ticket_fare?: number; expected_platform?: string;
  prediction?: { confirmation_probability?: number; label?: string; summary?: string };
}
export interface RcTrainHit {
  train_number: string; train_name: string; display_name?: string; source_station_code?: string; destination_station_code?: string;
  train_type?: string; running_days?: string[];
}
