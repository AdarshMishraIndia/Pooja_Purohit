import * as logger from "firebase-functions/logger";
import { HttpsError } from "firebase-functions/v2/https";
import { getRazorpayClient } from "../config/razorpay";

/** What the Android app needs to open Razorpay Checkout. */
export interface PaymentOrderResponse {
  bookingId: string;
  orderId: string;
  amountPaise: number;
  currency: "INR";
  keyId: string;
}

/** Razorpay order IDs look like "order_XXXX". Old stub IDs ("order_stub_…") must never be reused. */
const REAL_ORDER_ID = /^order_(?!stub_)[A-Za-z0-9]+$/;

interface EnsureOrderParams {
  bookingId: string;
  userId: string;
  purohitId: string;
  amountRupees: number;
  /** The booking's stored state, if it already exists. */
  existing?: { status?: unknown; amount?: unknown; razorpayOrderId?: unknown };
}

/**
 * Returns a usable Razorpay order for the booking: reuses the stored order when the
 * booking is still PENDING_PAYMENT at the same amount, otherwise creates a new one.
 * Amounts: bookings store rupees; Razorpay takes paise.
 */
export async function ensureRazorpayOrder(
  p: EnsureOrderParams
): Promise<{ orderId: string; amountPaise: number }> {
  const amountPaise = p.amountRupees * 100;
  const e = p.existing;

  if (
    e?.status === "PENDING_PAYMENT" &&
    e.amount === p.amountRupees &&
    typeof e.razorpayOrderId === "string" &&
    REAL_ORDER_ID.test(e.razorpayOrderId)
  ) {
    return { orderId: e.razorpayOrderId, amountPaise };
  }

  try {
    const order = await getRazorpayClient().orders.create({
      amount: amountPaise,
      currency: "INR",
      notes: { bookingId: p.bookingId, userId: p.userId, purohitId: p.purohitId },
    });
    return { orderId: order.id, amountPaise };
  } catch (e2) {
    logger.error(`[PaymentOrder] Razorpay order creation failed | bookingId=${p.bookingId}`, e2);
    throw new HttpsError("internal", "Could not start the payment. Please try again.");
  }
}
