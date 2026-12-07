package com.railflow.notification.service;

import com.railflow.common.event.BookingEvent;
import com.railflow.common.event.PaymentEvent;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

/** Renders human-readable messages. Returns empty for events that should not notify anyone. */
public final class MessageTemplates {

    public record Message(String subject, String body) {
    }

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm");

    private MessageTemplates() {
    }

    public static Optional<Message> forBooking(BookingEvent e) {
        String journey = String.format("%s %s | %s -> %s | %s", e.trainNumber(), e.trainName(), e.fromStation(),
                e.toStation(), e.departureTime() != null ? e.departureTime().format(WHEN) : e.journeyDate());
        return Optional.ofNullable(switch (e.type()) {
            case BOOKING_CREATED -> new Message("Seats held - complete payment | PNR " + e.pnr(),
                    "Your seats " + e.seats() + " are held.\n" + journey + "\nAmount due: INR " + e.amount()
                            + "\nPlease complete payment before " + e.holdExpiresAt() + " or the hold will be released.");
            case BOOKING_CONFIRMED -> new Message("Booking confirmed | PNR " + e.pnr(),
                    "Your ticket is confirmed.\n" + journey + "\nClass: " + e.coachType() + "  Seats: " + e.seats()
                            + "\nAmount paid: INR " + e.amount() + "\nHappy journey!");
            case BOOKING_CANCELLED -> new Message("Booking cancelled | PNR " + e.pnr(),
                    "Your booking has been cancelled" + (e.reason() != null ? " (" + e.reason() + ")" : "") + ".\n"
                            + journey + (e.refundAmount() != null && e.refundAmount().signum() > 0
                            ? "\nRefund of INR " + e.refundAmount() + " has been initiated." : ""));
            case BOOKING_EXPIRED -> new Message("Seat hold expired | PNR " + e.pnr(),
                    "Payment was not completed in time, so your held seats were released.\n" + journey);
            case BOOKING_FAILED -> new Message("Booking could not be completed | PNR " + e.pnr(),
                    "We received your payment but could not confirm the seats (" + e.reason() + ").\n"
                            + "A full refund of INR " + e.refundAmount() + " has been initiated.\n" + journey);
            case TRAIN_DELAYED -> new Message("Train delay alert | PNR " + e.pnr(),
                    "Train " + e.trainNumber() + " " + e.trainName() + " is " + e.reason() + ".\n" + journey);
            case WAITLIST_PROMOTED -> new Message("Ticket status updated | PNR " + e.pnr(),
                    "Good news - your waitlisted ticket moved up.\n" + journey + "\nCurrent status: " + e.seats()
                            + (e.reason() != null ? "\n" + e.reason() : ""));
            case WAITLIST_DROPPED -> new Message("Waitlisted passengers not confirmed | PNR " + e.pnr(),
                    "The chart has been prepared and some passengers on PNR " + e.pnr() + " remained waitlisted.\n"
                            + journey + "\nA refund of INR " + e.refundAmount() + " has been initiated.");
        });
    }

    public static Optional<Message> forPayment(PaymentEvent e) {
        return Optional.ofNullable(switch (e.type()) {
            case PAYMENT_FAILED -> new Message("Payment failed",
                    "Your payment of INR " + e.amount() + " failed" + (e.reason() != null ? ": " + e.reason() : "")
                            + ". Your seats remain held until the hold expires - you can retry.");
            case REFUND_COMPLETED -> new Message("Refund processed",
                    "A refund of INR " + e.amount() + " has been processed (ref " + e.providerReference()
                            + "). It may take 5-7 working days to reflect in your account.");
            default -> null;
        });
    }
}
