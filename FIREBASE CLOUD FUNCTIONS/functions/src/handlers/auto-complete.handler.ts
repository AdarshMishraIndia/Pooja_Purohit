import { onSchedule } from "firebase-functions/v2/scheduler";
import * as admin from "firebase-admin";
import * as logger from "firebase-functions/logger";
import {
  REGION,
  AUTO_COMPLETE_AFTER_MS,
  AUTO_COMPLETE_BATCH_LIMIT,
} from "../config/constants";
import { BookingData } from "../types";

const db = admin.firestore();

/**
 * Scheduled sweep (hourly): completes ACCEPTED bookings whose scheduled time
 * passed more than AUTO_COMPLETE_AFTER_MS ago and which the purohit never
 * marked COMPLETED.
 *
 * Why a sweep and not a Cloud Task per booking:
 *   - scheduledDate can be edited by the customer after acceptance, which would
 *     orphan a pre-enqueued task.
 *   - Cloud Tasks cannot delay beyond 30 days; the sweep has no such limit.
 *
 * Query: status == ACCEPTED only (single-field equality, no composite index).
 * The scheduledDate cut-off is applied in memory. ACCEPTED is a small, short-lived
 * set, so this stays cheap. If it grows large, add a composite index
 * (status ASC, scheduledDate ASC) and push the range into the query.
 *
 * Each booking is completed in a transaction that re-checks status and
 * scheduledDate, so a concurrent manual completion/cancellation/reschedule wins.
 *
 * Effect mirrors the OTP completion path (status=COMPLETED, completionOtp removed).
 * onBookingStatusUpdated then sends the usual "completed" notifications.
 * An audit flag autoCompleted=true is written.
 */
export const autoCompleteBookings = onSchedule(
  {
    region: REGION,
    schedule: "every 60 minutes",
    timeZone: "Asia/Kolkata",
    retryCount: 0,
  },
  async () => {
    const cutoffMs = Date.now() - AUTO_COMPLETE_AFTER_MS;

    const snap = await db
      .collection("bookings")
      .where("status", "==", "ACCEPTED")
      .get();

    const dueIds = snap.docs
      .filter((d) => {
        const ms = (d.data() as BookingData).scheduledDate?.toMillis?.();
        return typeof ms === "number" && ms <= cutoffMs;
      })
      .slice(0, AUTO_COMPLETE_BATCH_LIMIT)
      .map((d) => d.id);

    logger.info(
      `[AutoComplete] Sweep | accepted=${snap.size} due=${dueIds.length} cutoff=${new Date(cutoffMs).toISOString()}`
    );

    let completed = 0;
    for (const bookingId of dueIds) {
      try {
        const ref = db.collection("bookings").doc(bookingId);
        const done = await db.runTransaction(async (tx) => {
          const cur = await tx.get(ref);
          if (!cur.exists) return false;
          const b = cur.data() as BookingData;
          const ms = b.scheduledDate?.toMillis?.();
          if (b.status !== "ACCEPTED" || typeof ms !== "number" || ms > cutoffMs) {
            return false;
          }
          tx.update(ref, {
            status: "COMPLETED",
            completionOtp: admin.firestore.FieldValue.delete(),
            autoCompleted: true,
            updatedAt: admin.firestore.FieldValue.serverTimestamp(),
          });
          return true;
        });
        if (done) {
          completed++;
          logger.info(`[AutoComplete] Completed | bookingId=${bookingId}`);
        }
      } catch (e) {
        logger.error(`[AutoComplete] Failed | bookingId=${bookingId}`, e);
      }
    }

    logger.info(`[AutoComplete] Done | completed=${completed}/${dueIds.length}`);
  }
);
