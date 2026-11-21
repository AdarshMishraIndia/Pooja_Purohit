import { onCall, HttpsError } from "firebase-functions/v2/https";
import * as logger from "firebase-functions/logger";
import * as admin from "firebase-admin";
import { REGION } from "../config/constants";
import {
  RAZORPAY_API_SECRETS,
  RAZORPAY_KEY_ID,
  getRazorpayClient,
} from "../config/razorpay";

// ---------------------------------------------------------------------------
// Contract with the Android app
// ---------------------------------------------------------------------------

interface CreateBookingInput {
  purohitId: string;
  serviceId: string; // services/{slug} document ID
  scheduledDateMillis: number;
  address: string;
  latitude: number;
  longitude: number;
}

interface CreateBookingResponse {
  bookingId: string;
  orderId: string;
  amountPaise: number;
  currency: "INR";
  keyId: string;
}

/** Razorpay order IDs look like "order_XXXX". Old stub IDs ("order_stub_…") must never be reused. */
const REAL_ORDER_ID = /^order_(?!stub_)[A-Za-z0-9]+$/;

/** Statuses from which the same booking ID may be (re)started. */
const RESTARTABLE_STATUSES = ["PENDING_PAYMENT", "PAYMENT_FAILED"];

// ---------------------------------------------------------------------------
// Input validation
// ---------------------------------------------------------------------------

function isSafeId(value: unknown): value is string {
  return (
    typeof value === "string" &&
    value.length > 0 &&
    value.length <= 128 &&
    !value.includes("/")
  );
}

function parseInput(data: unknown): CreateBookingInput {
  const d = (data ?? {}) as Record<string, unknown>;

  if (!isSafeId(d.purohitId)) {
    throw new HttpsError("invalid-argument", "Invalid purohitId.");
  }
  if (!isSafeId(d.serviceId)) {
    throw new HttpsError("invalid-argument", "Invalid serviceId.");
  }
  if (
    typeof d.scheduledDateMillis !== "number" ||
    !Number.isInteger(d.scheduledDateMillis) ||
    d.scheduledDateMillis <= Date.now()
  ) {
    throw new HttpsError("invalid-argument", "Scheduled date must be in the future.");
  }
  if (typeof d.address !== "string" || d.address.trim().length === 0 || d.address.length > 500) {
    throw new HttpsError("invalid-argument", "Invalid address.");
  }
  if (
    typeof d.latitude !== "number" || !Number.isFinite(d.latitude) ||
    d.latitude < -90 || d.latitude > 90 ||
    typeof d.longitude !== "number" || !Number.isFinite(d.longitude) ||
    d.longitude < -180 || d.longitude > 180
  ) {
    throw new HttpsError("invalid-argument", "Invalid coordinates.");
  }

  return {
    purohitId: d.purohitId,
    serviceId: d.serviceId,
    scheduledDateMillis: d.scheduledDateMillis,
    address: d.address.trim(),
    latitude: d.latitude,
    longitude: d.longitude,
  };
}

// ---------------------------------------------------------------------------
// Callable: createBookingAndOrder
// ---------------------------------------------------------------------------

/**
 * Creates (or restarts) a PENDING_PAYMENT booking and a Razorpay order for it.
 *
 * The client sends WHAT to book; the server decides the price, the names and the
 * phone numbers from Firestore. The client never supplies an amount.
 *
 * Writing the booking as PENDING_PAYMENT starts the existing payment-reminder chain
 * (onBookingStatusUpdated). Only the Razorpay webhook may move it to PAYMENT_DONE.
 */
export const createBookingAndOrder = onCall(
  { region: REGION, secrets: RAZORPAY_API_SECRETS },
  async (request): Promise<CreateBookingResponse> => {
    const uid = request.auth?.uid;
    if (!uid) {
      throw new HttpsError("unauthenticated", "Sign in to book.");
    }

    const input = parseInput(request.data);
    if (input.purohitId === uid) {
      throw new HttpsError("failed-precondition", "You cannot book yourself.");
    }

    const db = admin.firestore();

    // 1. Load everything the booking depends on, in parallel.
    const [purohitSnap, serviceSnap, userSnap, bookerPurohitSnap] = await Promise.all([
      db.collection("purohits").doc(input.purohitId).get(),
      db.collection("services").doc(input.serviceId).get(),
      db.collection("users").doc(uid).get(),
      db.collection("purohits").doc(uid).get(), // a purohit may book another purohit
    ]);

    const purohit = purohitSnap.data();
    if (!purohit || purohit.isVerified !== true || purohit.isAvailable !== true) {
      throw new HttpsError("failed-precondition", "This purohit is not available.");
    }
    const offered: unknown = purohit.serviceIds;
    if (!Array.isArray(offered) || !offered.includes(input.serviceId)) {
      throw new HttpsError("failed-precondition", "This purohit does not offer that service.");
    }

    const service = serviceSnap.data();
    if (!service || service.isActive === false) {
      throw new HttpsError("not-found", "Service not found.");
    }
    const price: unknown = service.price;
    if (typeof price !== "number" || !Number.isInteger(price) || price <= 0) {
      throw new HttpsError("failed-precondition", "This service has no price set.");
    }

    const booker = (bookerPurohitSnap.exists ? bookerPurohitSnap : userSnap).data();
    if (!booker) {
      throw new HttpsError("failed-precondition", "Complete your profile before booking.");
    }

    // 2. Same ID scheme as the old client: {userId}_{purohitId}_{epochMinutes}.
    const bookingId = `${uid}_${input.purohitId}_${Math.floor(input.scheduledDateMillis / 60000)}`;
    const bookingRef = db.collection("bookings").doc(bookingId);
    const existing = (await bookingRef.get()).data();
    if (existing && !RESTARTABLE_STATUSES.includes(existing.status)) {
      throw new HttpsError("already-exists", "A booking for this slot already exists.");
    }

    // 3. Reuse a still-valid order, otherwise create one. Amount is in paise.
    const amountPaise = price * 100;
    let orderId: string;
    if (
      existing?.status === "PENDING_PAYMENT" &&
      existing.amount === price &&
      typeof existing.razorpayOrderId === "string" &&
      REAL_ORDER_ID.test(existing.razorpayOrderId)
    ) {
      orderId = existing.razorpayOrderId;
    } else {
      try {
        const order = await getRazorpayClient().orders.create({
          amount: amountPaise,
          currency: "INR",
          notes: { bookingId, userId: uid, purohitId: input.purohitId },
        });
        orderId = order.id;
      } catch (e) {
        logger.error(`[CreateBooking] Razorpay order creation failed | bookingId=${bookingId}`, e);
        throw new HttpsError("internal", "Could not start the payment. Please try again.");
      }
    }

    // 4. Write the booking atomically, re-checking status to close the double-tap race.
    await db.runTransaction(async (tx) => {
      const current = (await tx.get(bookingRef)).data();
      if (current && !RESTARTABLE_STATUSES.includes(current.status)) {
        throw new HttpsError("already-exists", "A booking for this slot already exists.");
      }
      tx.set(bookingRef, {
        bookingId,
        userId: uid,
        userName: booker.name ?? "",
        userPhone: booker.phone ?? "",
        purohitId: input.purohitId,
        purohitName: purohit.name ?? "",
        purohitPhone: purohit.phone ?? "",
        serviceName: service.name ?? "",
        amount: price,
        status: "PENDING_PAYMENT",
        razorpayOrderId: orderId,
        razorpayPaymentId: "",
        scheduledDate: admin.firestore.Timestamp.fromMillis(input.scheduledDateMillis),
        address: input.address,
        coordinates: { latitude: input.latitude, longitude: input.longitude },
        createdAt: current?.createdAt ?? admin.firestore.FieldValue.serverTimestamp(),
        updatedAt: admin.firestore.FieldValue.serverTimestamp(),
      });
    });

    logger.info(`[CreateBooking] Ready for payment | bookingId=${bookingId} orderId=${orderId}`);

    return {
      bookingId,
      orderId,
      amountPaise,
      currency: "INR",
      keyId: RAZORPAY_KEY_ID.value(),
    };
  }
);