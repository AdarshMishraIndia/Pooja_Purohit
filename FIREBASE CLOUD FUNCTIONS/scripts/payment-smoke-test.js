"use strict";
/**
 * Payment smoke test: sends correctly signed FAKE Razorpay webhooks to the DEPLOYED
 * razorpayWebhook function and verifies the effect on Firestore.
 *
 * Safe by design:
 *   - every document it creates has an ID starting with "smoketest_" and uses fake users;
 *   - it refuses to run against any project other than EXPECTED_PROJECT;
 *   - it deletes everything it created when it finishes (use --keep to inspect first).
 *
 * Required environment (set in your PowerShell session, never in a file):
 *   GOOGLE_APPLICATION_CREDENTIALS  path to the service-account JSON
 *   RAZORPAY_WEBHOOK_SECRET         the same value stored in Secret Manager
 */
const crypto = require("crypto");
const fs = require("fs");
const path = require("path");
const admin = require(path.join(__dirname, "..", "functions", "node_modules", "firebase-admin"));

const EXPECTED_PROJECT = "pooja-purohit-33b59";
const WEBHOOK_URL = `https://asia-south1-${EXPECTED_PROJECT}.cloudfunctions.net/razorpayWebhook`;

const USER = "smoketest_user";
const PUROHIT = "smoketest_purohit";

// ── ids used by the scenarios ────────────────────────────────────────────────
const B = {
  ok:       { id: "smoketest_booking_ok",       order: "order_SmokeOk1",   pay: "pay_SmokeOk1" },
  mismatch: { id: "smoketest_booking_mismatch", order: "order_SmokeMis1",  pay: "pay_SmokeMis1" },
  cancelled:{ id: "smoketest_booking_cancelled",order: "order_SmokeCan1",  pay: "pay_SmokeCan1" },
  failed:   { id: "smoketest_booking_failed",   order: "order_SmokeFail1", pay: "pay_SmokeFail1" },
};
const UNKNOWN = { order: "order_SmokeNone1", pay: "pay_SmokeNone1" };
const ALL_PAYMENT_IDS = [B.ok.pay, B.mismatch.pay, B.cancelled.pay, B.failed.pay, UNKNOWN.pay];
const AMOUNT_RUPEES = 500;

// ── setup guards ─────────────────────────────────────────────────────────────
const SECRET = process.env.RAZORPAY_WEBHOOK_SECRET || "";
const CRED = process.env.GOOGLE_APPLICATION_CREDENTIALS || "";

function fail(msg) { console.error("\nABORTED: " + msg + "\n"); process.exit(2); }

if (!CRED || !fs.existsSync(CRED)) fail("GOOGLE_APPLICATION_CREDENTIALS is not set or the file does not exist.");
if (SECRET.length < 16 || /\s/.test(SECRET)) {
  fail("RAZORPAY_WEBHOOK_SECRET is missing, too short, or contains whitespace/newlines.");
}
let credProject;
try { credProject = JSON.parse(fs.readFileSync(CRED, "utf8")).project_id; } catch { fail("Cannot read the credentials file."); }
if (credProject !== EXPECTED_PROJECT) fail(`Credentials belong to "${credProject}", expected "${EXPECTED_PROJECT}".`);

admin.initializeApp({ credential: admin.credential.applicationDefault(), projectId: EXPECTED_PROJECT });
const db = admin.firestore();
const Timestamp = admin.firestore.Timestamp;

// ── helpers ──────────────────────────────────────────────────────────────────
function bookingDoc(b, status) {
  const now = Timestamp.now();
  return {
    bookingId: b.id, userId: USER, userName: "Smoke Test User", userPhone: "+910000000000",
    purohitId: PUROHIT, purohitName: "Smoke Test Purohit", purohitPhone: "+910000000001",
    serviceId: "smoketest_service", serviceName: "Smoke Test Service",
    amount: AMOUNT_RUPEES, status, razorpayOrderId: b.order, razorpayPaymentId: "",
    scheduledDate: Timestamp.fromMillis(Date.now() + 7 * 24 * 3600 * 1000),
    address: "Smoke test address", coordinates: { latitude: 0, longitude: 0 },
    createdAt: now, updatedAt: now,
  };
}

async function setup() {
  await db.collection("bookings").doc(B.ok.id).set(bookingDoc(B.ok, "PENDING_PAYMENT"));
  await db.collection("bookings").doc(B.mismatch.id).set(bookingDoc(B.mismatch, "PENDING_PAYMENT"));
  await db.collection("bookings").doc(B.cancelled.id).set(bookingDoc(B.cancelled, "AUTO_CANCELLED"));
  await db.collection("bookings").doc(B.failed.id).set(bookingDoc(B.failed, "PENDING_PAYMENT"));
}

async function cleanup() {
  for (const b of Object.values(B)) await db.collection("bookings").doc(b.id).delete();
  for (const p of ALL_PAYMENT_IDS) await db.collection("paymentIssues").doc(p).delete();
  await db.recursiveDelete(db.collection("notifications").doc(USER));
  await db.recursiveDelete(db.collection("notifications").doc(PUROHIT));
}

function paymentEntity(id, orderId, amountPaise) {
  return { id, entity: "payment", amount: amountPaise, currency: "INR", status: "captured", order_id: orderId, method: "upi" };
}

/** Signs the exact body string it sends, like Razorpay does. */
async function send({ event, payment, eventId, secret = SECRET, tamper = false, method = "POST" }) {
  const body = JSON.stringify({
    entity: "event", account_id: "acc_smoketest", event, contains: ["payment"],
    payload: { payment: { entity: payment } }, created_at: Math.floor(Date.now() / 1000),
  });
  const signature = crypto.createHmac("sha256", secret).update(body).digest("hex");
  const sentBody = tamper ? body.replace(/"amount":\d+/, '"amount":1') : body;
  const res = await fetch(WEBHOOK_URL, {
    method,
    headers: { "content-type": "application/json", "x-razorpay-signature": signature, "x-razorpay-event-id": eventId },
    body: method === "POST" ? sentBody : undefined,
  });
  return { status: res.status, text: await res.text() };
}

const getBooking = async (b) => (await db.collection("bookings").doc(b.id).get()).data();
const getIssue = async (payId) => (await db.collection("paymentIssues").doc(payId).get()).data();

// ── scenarios ────────────────────────────────────────────────────────────────
const results = [];
function record(name, pass, detail) {
  results.push({ name, pass });
  console.log(`${pass ? "PASS" : "FAIL"}  ${name}${pass ? "" : "  ->  " + detail}`);
}

async function run() {
  const stamp = Date.now();
  const amountPaise = AMOUNT_RUPEES * 100;

  // 1. Happy path
  const okEvent = { event: "payment.captured", payment: paymentEntity(B.ok.pay, B.ok.order, amountPaise), eventId: `evt_smoke_ok_${stamp}` };
  let r = await send(okEvent);
  let bk = await getBooking(B.ok);
  let issue = await getIssue(B.ok.pay);
  record("1 captured payment marks booking PAYMENT_DONE",
    r.status === 200 && bk.status === "PAYMENT_DONE" && bk.razorpayPaymentId === B.ok.pay && !issue,
    `http=${r.status} status=${bk.status} paymentId=${bk.razorpayPaymentId} issue=${JSON.stringify(issue)}` +
    (r.status === 400 ? "  (signature rejected: the secret you exported differs from the deployed one)" : ""));

  // 2. Duplicate delivery of the same event
  r = await send(okEvent);
  bk = await getBooking(B.ok);
  issue = await getIssue(B.ok.pay);
  record("2 duplicate event is harmless",
    r.status === 200 && bk.status === "PAYMENT_DONE" && bk.razorpayPaymentId === B.ok.pay && !issue,
    `http=${r.status} status=${bk.status} issue=${JSON.stringify(issue)}`);

  // 3. Amount mismatch
  r = await send({ event: "payment.captured", payment: paymentEntity(B.mismatch.pay, B.mismatch.order, 10000), eventId: `evt_smoke_mis_${stamp}` });
  bk = await getBooking(B.mismatch);
  issue = await getIssue(B.mismatch.pay);
  record("3 wrong amount is NOT applied and is recorded",
    r.status === 200 && bk.status === "PENDING_PAYMENT" && issue && issue.reason === "AMOUNT_MISMATCH",
    `http=${r.status} status=${bk.status} issue=${JSON.stringify(issue)}`);

  // 4. Booking already cancelled
  r = await send({ event: "payment.captured", payment: paymentEntity(B.cancelled.pay, B.cancelled.order, amountPaise), eventId: `evt_smoke_can_${stamp}` });
  bk = await getBooking(B.cancelled);
  issue = await getIssue(B.cancelled.pay);
  record("4 payment on a cancelled booking is NOT applied and is recorded",
    r.status === 200 && bk.status === "AUTO_CANCELLED" && issue && issue.reason === "BOOKING_NOT_PAYABLE",
    `http=${r.status} status=${bk.status} issue=${JSON.stringify(issue)}`);

  // 5. Unknown order
  r = await send({ event: "payment.captured", payment: paymentEntity(UNKNOWN.pay, UNKNOWN.order, amountPaise), eventId: `evt_smoke_none_${stamp}` });
  issue = await getIssue(UNKNOWN.pay);
  record("5 payment for an unknown order is recorded",
    r.status === 200 && issue && issue.reason === "ORDER_NOT_FOUND",
    `http=${r.status} issue=${JSON.stringify(issue)}`);

  // 6. payment.failed changes nothing
  r = await send({ event: "payment.failed", payment: { ...paymentEntity(B.failed.pay, B.failed.order, amountPaise), status: "failed" }, eventId: `evt_smoke_fail_${stamp}` });
  bk = await getBooking(B.failed);
  record("6 payment.failed leaves the booking PENDING_PAYMENT",
    r.status === 200 && bk.status === "PENDING_PAYMENT" && bk.razorpayPaymentId === "",
    `http=${r.status} status=${bk.status}`);

  // 7. Wrong secret
  r = await send({ event: "payment.captured", payment: paymentEntity("pay_SmokeBad1", B.ok.order, amountPaise), eventId: `evt_smoke_bad_${stamp}`, secret: SECRET + "x" });
  record("7 forged signature is rejected", r.status === 400, `http=${r.status}`);

  // 8. Body altered after signing
  r = await send({ event: "payment.captured", payment: paymentEntity("pay_SmokeTamper1", B.ok.order, amountPaise), eventId: `evt_smoke_tamper_${stamp}`, tamper: true });
  record("8 tampered body is rejected", r.status === 400, `http=${r.status}`);

  // 9. Wrong HTTP method
  r = await send({ event: "payment.captured", payment: paymentEntity("pay_SmokeGet1", B.ok.order, amountPaise), eventId: `evt_smoke_get_${stamp}`, method: "GET" });
  record("9 non-POST is rejected", r.status === 405, `http=${r.status}`);
}

async function main() {
  const keep = process.argv.includes("--keep");
  if (process.argv[2] === "cleanup") { await cleanup(); console.log("Cleaned up."); return; }

  console.log(`Project: ${EXPECTED_PROJECT}\nWebhook: ${WEBHOOK_URL}\n`);
  await cleanup();
  await setup();
  try {
    await run();
  } finally {
    if (keep) console.log("\n--keep given: test data left in place. Remove it with:  node scripts\\payment-smoke-test.js cleanup");
    else { await cleanup(); console.log("\nTest data removed."); }
  }
  const failed = results.filter((x) => !x.pass).length;
  console.log(`\n${results.length - failed}/${results.length} passed.`);
  process.exit(failed ? 1 : 0);
}

main().catch((e) => { console.error(e); process.exit(2); });
