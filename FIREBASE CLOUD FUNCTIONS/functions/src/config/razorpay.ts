import { defineSecret } from "firebase-functions/params";
import Razorpay from "razorpay";

/**
 * Razorpay credentials, stored in Firebase Secret Manager.
 *
 * A function can read a secret's value only if it lists the secret in its
 * `secrets: [...]` option; otherwise `.value()` throws at runtime.
 */
export const RAZORPAY_KEY_ID = defineSecret("RAZORPAY_KEY_ID");
export const RAZORPAY_KEY_SECRET = defineSecret("RAZORPAY_KEY_SECRET");
export const RAZORPAY_WEBHOOK_SECRET = defineSecret("RAZORPAY_WEBHOOK_SECRET");

/** Secrets a function needs in order to call Razorpay's REST API. */
export const RAZORPAY_API_SECRETS = [RAZORPAY_KEY_ID, RAZORPAY_KEY_SECRET];

let client: Razorpay | null = null;

/**
 * Lazily builds the Razorpay client. It must not be created at module load:
 * Firebase loads your code at deploy time, when secret values are unavailable.
 */
export function getRazorpayClient(): Razorpay {
  if (!client) {
    client = new Razorpay({
      key_id: RAZORPAY_KEY_ID.value(),
      key_secret: RAZORPAY_KEY_SECRET.value(),
    });
  }
  return client;
}