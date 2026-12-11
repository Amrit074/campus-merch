# Campus Merch

**Maintained by [Amrit Raj](https://github.com/Amrit074).**

Campus-scoped event merchandise for a placement demo. A coordinator approves a proposal and appoints a seller. A verified buyer follows the share link, selects a garment or combo, and requests a preorder. The seller accepts, the app confirms payment, and the paid garments enter the production list for pickup.

## Run locally

Install Java 17+, Maven, and Node.js 20+. From this directory, run:

```powershell
npm.cmd ci
npm.cmd run build
mvn package
java -jar target/campus-merch-demo.jar
```

Open [http://localhost:8091](http://localhost:8091). The default is a persistent local H2 database in Oracle compatibility mode. For a fresh isolated run, set `DB_URL` to `jdbc:h2:mem:campus;MODE=Oracle;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1` before launching. The project also accepts `DB_URL=jdbc:oracle:thin:@//localhost:1521/FREEPDB1`, `DB_USER`, and `DB_PASSWORD` for an Oracle Database Free schema with DDL permissions. The first startup initializes the empty schema from `src/main/resources/schema.sql`.

Demo accounts share `CampusDemo!26`. Use `student@demo.campus`, `seller@demo.campus`, `coordinator@demo.campus`, `finance@demo.campus`, `admin@demo.campus`, `platform@demo.campus`, and `external@demo.campus`. The external account belongs to Southbank. An additional account, `pending@demo.campus`, becomes available after college admin verification. The sign-in dialog has demo shortcuts. The demo data and accounts are for local demonstrations.

## Walkthrough

1. Open the pre-published Circuit ’26 collection. Share its link or scan its storefront QR. With the external account, you can preview the storefront and the API returns `403` on preorder.
2. As the student, put an L hoodie and M T-shirt into one ₹1,149 combo request. Open the seller's workspace and accept it. Check out as the buyer after acceptance.
3. With an unconfigured gateway, the UI explicitly offers simulated payment. Confirm it, then open the seller’s production list and mark the order ready and collected.
4. For the approval demo, submit a new proposal. Review it as coordinator, appoint a seller, add an offer and submit a payment profile. Sign in as finance to approve the destination before the seller publishes. Student-led proposals take a permission PDF. The seller can also submit a fictional UPI ID, QR, or masked bank details. A buyer can submit a simulated payment reference for finance to confirm.

## Razorpay Test Mode

Set `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, and `RAZORPAY_WEBHOOK_SECRET` in your shell or deployment secrets. Set `CAMPUS_ORIGIN` to the HTTPS staging origin and `HTTPS_ONLY=true` when serving over HTTPS. Configure the gateway to capture test payments and send `order.paid` to `/api/webhooks/razorpay` on the public staging origin. Use test credentials and a test payment method. The server creates the order, verifies the signed captured-payment event, and records it exactly once. The deployment needs a persistent database and an appropriately provisioned test account. The local simulation runs only when the gateway key is absent and demo mode is active.

A gateway profile routes through the configured Razorpay test merchant. The direct destination workflow is simulated. Live per-seller settlement would require onboarding linked accounts under an approved merchant arrangement.

## Architecture and performance

React and Spring Boot use one origin. Controllers delegate SQL to a pooled JDBC connection. Campus access is checked against the resource’s current college. Product prices are snapshotted at request time, reservations for a combo commit in one transaction, and the payment transaction locks the order it completes. The schema indexes the primary inbox and catalog queries. The storefront uses a small cache window, compressed static responses, compressed WebP images, and checkout scripts load only when requested.

Use `node scripts/verify.mjs` against an isolated demo run on port 8091. It exercises cross-college denial, proposal approval, direct transfer review, checkout simulation, pricing, fulfillment, and a warm storefront API latency sample. The script changes demo data. It does not submit a payment to Razorpay.

The demo product images are available as lightweight WebP assets in `frontend/public/media`.
