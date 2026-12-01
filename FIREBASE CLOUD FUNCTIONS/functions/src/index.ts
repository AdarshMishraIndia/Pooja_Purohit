/**
 * Pooja Purohit — Cloud Functions Entry Point
 *
 * Exported functions:
 *
 *   onBookingStatusUpdated   — Firestore trigger on bookings/{bookingId}
 *                              Dispatches status-specific notifications.
 *                              Schedules Cloud Tasks on:
 *                                PENDING_PAYMENT → payment reminder chain
 *                                PAYMENT_DONE    → booking reminder chain
 *                                ACCEPTED        → day-prior reminder
 *
 *   processPaymentReminder   — Cloud Tasks handler (queue: processPaymentReminder)
 *                              Fires every 15 min up to 4 times (1 hour) while PENDING_PAYMENT.
 *                              Auto-cancels with reason=NO_PAYMENT on exhaustion.
 *
 *   processBookingReminder   — Cloud Tasks handler (queue: processBookingReminder)
 *                              Fires every 15 min up to 4 times (1 hour) while PAYMENT_DONE.
 *                              Auto-cancels with reason=NO_PUROHIT_RESPONSE on exhaustion.
 *
 *   processDayPriorReminder  — Cloud Tasks handler (queue: processDayPriorReminder)
 *                              Fires once at T-24h. Status-gated to ACCEPTED.
 *
 *   onCompletionOtpWritten   — Firestore trigger on bookings/{bookingId}
 *                              Fires when completionOtp field is newly written.
 *                              Notifies user only via Firestore notification entry + FCM push.
 *                              OTP appears in BookingCard, BookingDetailsScreen, Notifications.
*   createBookingAndOrder    — Callable (HTTPS). Validates the booking request, takes the price
 *                              and names from Firestore (never from the client), writes the
 *                              booking as PENDING_PAYMENT and creates the Razorpay order.
 *
 *   razorpayWebhook          — HTTPS endpoint for Razorpay webhooks. Verifies the signature on
 *                              the raw body; on payment.captured moves PENDING_PAYMENT →
 *                              PAYMENT_DONE (idempotent). Anomalies go to paymentIssues/{paymentId}.
 *
 *   autoCompleteBookings     — Scheduled (hourly). ACCEPTED bookings still not COMPLETED 24h after
 *                              scheduledDate are set to COMPLETED (autoCompleted=true).
 *
 * Queue names MUST match the exported function names exactly.
 * Firebase resolves Cloud Run service URLs by these names at enqueue time.
 */

import * as admin from "firebase-admin";

admin.initializeApp();

export { onBookingStatusUpdated, onCompletionOtpWritten } from "./handlers/booking-status.handler";
export { processPaymentReminder }  from "./handlers/payment-reminder.handler";
export { processBookingReminder }  from "./handlers/booking-reminder.handler";
export { processDayPriorReminder } from "./handlers/day-prior-reminder.handler";
export { createBookingAndOrder } from "./handlers/create-booking.handler";
export { getOrderForBooking } from "./handlers/get-order-for-booking.handler";
export { razorpayWebhook } from "./handlers/razorpay-webhook.handler";
export { autoCompleteBookings } from "./handlers/auto-complete.handler";