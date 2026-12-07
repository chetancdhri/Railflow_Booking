export interface Station { id: number; code: string; name: string; city: string }

export interface SearchClass { coachType: string; label: string; fare: number; totalSeats: number }
export interface TrainResult {
  runId: number; trainNumber: string; trainName: string; trainType: string; runDate: string;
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
