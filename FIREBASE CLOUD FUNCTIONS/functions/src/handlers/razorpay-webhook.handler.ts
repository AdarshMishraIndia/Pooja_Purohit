import { onRequest } from "firebase-functions/v2/https";
import * as logger from "firebase-functions/logger";
import * as admin from "firebase-admin";
import * as crypto from "crypto";
import { REGION } from "../config/constants";
import { RAZORPAY_WEBHOOK_SECRET } from "../config/razorpay";

// ---------------------------------------------------------------------------
// Payload shape (only the fields we read)
// ---------------------------------------------------------------------------

interface RazorpayPaymentEntity {
  id?: unknown;
  order_id?: unknown;
  amount?: unknown; // paise
  currency?: unknown;
}

interface RazorpayEvent {
  event?: unknown;
  payload?: { payment?: { entity?: RazorpayPaymentEntity } };
}

/** Statuses a captured payment is allowed to complete. */
const PAYABLE_STATUSES = ["PENDING_PAYMENT", "PAYMENT_FAILED"];

// ---------------------------------------------------------------------------
// Signature verification
// ---------------------------------------------------------------------------

/**
 * HMAC-SHA256 hex digest of the RAW body, keyed with the webhook secret.
 * Compared in constant time. The body must never be parsed or re-serialised first.
 */
function isValidSignature(rawBody: Buffer, signature: string, secret: string): boolean {
  const expected = Buffer.from(
    crypto.createHmac("sha256", secret).update(rawBody).digest("hex"),
    "utf8"
  );
  const received = Buffer.from(signature, "utf8");
  return expected.length === received.length && crypto.timingSafeEqual(expected, received);
}

// ---------------------------------------------------------------------------
// payment.captured
// ---------------------------------------------------------------------------

async function handlePaymentCaptured(
  payment: RazorpayPaymentEntity,
  eventId: string
): Promise<void> {
  const { id: paymentId, order_id: orderId, amount, currency } = payment;
  if (
    typeof paymentId !== "string" ||
    typeof orderId !== "string" ||
    typeof amount !== "number" ||
    typeof currency !== "string"
  ) {
    logger.error(`[RazorpayWebhook] Malformed payment.captured | eventId=${eventId}`);
    return;
  }

  const db = admin.firestore();
  const issueRef = db.collection("paymentIssues").doc(paymentId);

  const matches = await db
    .collection("bookings")
    .where("razorpayOrderId", "==", orderId)
    .limit(2)
    .get();

  // Money was captured but we cannot attach it to exactly one booking.
  if (matches.size !== 1) {
    const reason = matches.empty ? "ORDER_NOT_FOUND" : "MULTIPLE_BOOKINGS_FOR_ORDER";
    await issueRef.set(
      {
        paymentId, orderId, amountPaise: amount, currency, reason, eventId,
        resolved: false,
        updatedAt: admin.firestore.FieldValue.serverTimestamp(),
      },
      { merge: true }
    );
    logger.error(`[RazorpayWebhook] ${reason} | paymentId=${paymentId} orderId=${orderId}`);
    return;
  }

  const bookingRef = matches.docs[0].ref;

  await db.runTransaction(async (tx) => {
    const booking = (await tx.get(bookingRef)).data();

    if (!booking) {
      throw new Error(`Booking vanished mid-transaction | ${bookingRef.id}`);
    }

    // Duplicate delivery of an event we already applied.
    if (booking.status === "PAYMENT_DONE" && booking.razorpayPaymentId === paymentId) {
      logger.info(`[RazorpayWebhook] Duplicate, already applied | bookingId=${bookingRef.id}`);
      return;
    }

    let reason: string | null = null;
    if (!PAYABLE_STATUSES.includes(booking.status)) {
      reason = "BOOKING_NOT_PAYABLE";
    } else if (booking.amount * 100 !== amount || currency !== "INR") {
      reason = "AMOUNT_MISMATCH";
    }

    if (reason) {
      tx.set(
        issueRef,
        {
          paymentId, orderId, bookingId: bookingRef.id, bookingStatus: booking.status,
          amountPaise: amount, currency, reason, eventId,
          resolved: false,
          updatedAt: admin.firestore.FieldValue.serverTimestamp(),
        },
        { merge: true }
      );
      logger.error(
        `[RazorpayWebhook] ${reason} | bookingId=${bookingRef.id} status=${booking.status} paymentId=${paymentId}`
      );
      return;
    }

    // The only place in the system that marks a booking as paid.
    tx.update(bookingRef, {
      status: "PAYMENT_DONE",
      razorpayPaymentId: paymentId,
      updatedAt: admin.firestore.FieldValue.serverTimestamp(),
    });
    logger.info(`[RazorpayWebhook] PAYMENT_DONE | bookingId=${bookingRef.id} paymentId=${paymentId}`);
  });
}

// ---------------------------------------------------------------------------
// HTTP entry point
// ---------------------------------------------------------------------------

/**
 * Razorpay webhook receiver. Authoritative source of "this booking is paid".
 *
 * Idempotent by design: a booking only moves PENDING_PAYMENT/PAYMENT_FAILED → PAYMENT_DONE,
 * inside a transaction, so duplicate or out-of-order deliveries are harmless.
 *
 * Response codes: 400 = bad signature (never retry-worthy), 200 = handled or intentionally
 * ignored, 500 = our own transient failure (Razorpay will retry).
 */
export const razorpayWebhook = onRequest(
  { region: REGION, secrets: [RAZORPAY_WEBHOOK_SECRET], timeoutSeconds: 30, maxInstances: 10 },
  async (req, res) => {
    if (req.method !== "POST") {
      res.status(405).send("Method Not Allowed");
      return;
    }

    const signature = req.get("x-razorpay-signature");
    const rawBody = req.rawBody;
    if (!signature || !rawBody || !isValidSignature(rawBody, signature, RAZORPAY_WEBHOOK_SECRET.value())) {
      logger.warn("[RazorpayWebhook] Rejected: missing or invalid signature");
      res.status(400).send("Invalid signature");
      return;
    }

    const eventId = req.get("x-razorpay-event-id") ?? "unknown";

    let body: RazorpayEvent;
    try {
      body = JSON.parse(rawBody.toString("utf8")) as RazorpayEvent;
    } catch {
      // Signed but unparseable: retrying cannot help.
      logger.error(`[RazorpayWebhook] Signed body is not valid JSON | eventId=${eventId}`);
      res.status(200).send("ignored");
      return;
    }

    try {
      switch (body.event) {
        case "payment.captured":
          await handlePaymentCaptured(body.payload?.payment?.entity ?? {}, eventId);
          break;
        case "payment.failed":
          // Razorpay lets the customer retry on the same order, so a failed attempt is
          // not terminal. We only log; the payment-reminder chain handles abandonment.
          logger.info(
            `[RazorpayWebhook] payment.failed (no state change) | orderId=${body.payload?.payment?.entity?.order_id} eventId=${eventId}`
          );
          break;
        default:
          logger.debug(`[RazorpayWebhook] Ignored event=${String(body.event)} eventId=${eventId}`);
      }
      res.status(200).send("ok");
    } catch (e) {
      logger.error(`[RazorpayWebhook] Processing failed | eventId=${eventId}`, e);
      res.status(500).send("error");
    }
  }
);