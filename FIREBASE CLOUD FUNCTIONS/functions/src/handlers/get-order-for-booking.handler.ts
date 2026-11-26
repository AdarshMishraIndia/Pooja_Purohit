import { onCall, HttpsError } from "firebase-functions/v2/https";
import * as logger from "firebase-functions/logger";
import * as admin from "firebase-admin";
import { REGION } from "../config/constants";
import { RAZORPAY_API_SECRETS, RAZORPAY_KEY_ID } from "../config/razorpay";
import { PaymentOrderResponse, ensureRazorpayOrder } from "../services/payment-order.service";

/** Statuses from which a booking may (re)start payment. */
const PAYABLE_STATUSES = ["PENDING_PAYMENT", "PAYMENT_FAILED"];

/**
 * "Pay now" for a booking that already exists (e.g. the customer left checkout and
 * comes back from the Bookings screen).
 *
 * The amount is the one the server wrote when it created the booking; the client supplies
 * only the booking ID. Bookings without `serviceId` predate server-side pricing and are
 * refused, because their amount was supplied by the client.
 */
export const getOrderForBooking = onCall(
  { region: REGION, secrets: RAZORPAY_API_SECRETS },
  async (request): Promise<PaymentOrderResponse> => {
    const uid = request.auth?.uid;
    if (!uid) {
      throw new HttpsError("unauthenticated", "Sign in to pay.");
    }

    const bookingId: unknown = (request.data as { bookingId?: unknown } | null)?.bookingId;
    if (
      typeof bookingId !== "string" ||
      bookingId.length === 0 ||
      bookingId.length > 256 ||
      bookingId.includes("/")
    ) {
      throw new HttpsError("invalid-argument", "Invalid bookingId.");
    }

    const db = admin.firestore();
    const bookingRef = db.collection("bookings").doc(bookingId);
    const booking = (await bookingRef.get()).data();

    // Same answer for "missing" and "someone else's" so booking IDs cannot be probed.
    if (!booking || booking.userId !== uid) {
      throw new HttpsError("not-found", "Booking not found.");
    }
    if (booking.status === "PAYMENT_DONE") {
      throw new HttpsError("already-exists", "This booking is already paid.");
    }
    if (!PAYABLE_STATUSES.includes(booking.status)) {
      throw new HttpsError("failed-precondition", "This booking can no longer be paid.");
    }
    if (typeof booking.serviceId !== "string") {
      throw new HttpsError(
        "failed-precondition",
        "This booking was made with an older version of the app. Please make a new booking."
      );
    }
    if (typeof booking.amount !== "number" || !Number.isInteger(booking.amount) || booking.amount <= 0) {
      throw new HttpsError("failed-precondition", "This booking has no valid amount.");
    }
    if (
      !(booking.scheduledDate instanceof admin.firestore.Timestamp) ||
      booking.scheduledDate.toMillis() <= Date.now()
    ) {
      throw new HttpsError("failed-precondition", "The scheduled time has already passed.");
    }

    const { orderId, amountPaise } = await ensureRazorpayOrder({
      bookingId,
      userId: uid,
      purohitId: booking.purohitId,
      amountRupees: booking.amount,
      existing: booking,
    });

    // Persist a new order, and revive a PAYMENT_FAILED booking as PENDING_PAYMENT.
    if (orderId !== booking.razorpayOrderId || booking.status !== "PENDING_PAYMENT") {
      await db.runTransaction(async (tx) => {
        const current = (await tx.get(bookingRef)).data();
        if (!current || !PAYABLE_STATUSES.includes(current.status)) {
          throw new HttpsError("failed-precondition", "This booking can no longer be paid.");
        }
        tx.update(bookingRef, {
          razorpayOrderId: orderId,
          status: "PENDING_PAYMENT",
          updatedAt: admin.firestore.FieldValue.serverTimestamp(),
        });
      });
    }

    logger.info(`[GetOrderForBooking] Ready for payment | bookingId=${bookingId} orderId=${orderId}`);

    return {
      bookingId,
      orderId,
      amountPaise,
      currency: "INR",
      keyId: RAZORPAY_KEY_ID.value(),
    };
  }
);
