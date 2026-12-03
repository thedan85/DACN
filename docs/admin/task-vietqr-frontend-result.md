# VietQR + GHN: frontend result

## Progress

- Read backend result, approved plan, frontend environment and verification rules. Backend dev profile can use a shared database; no backend will be started or shared data modified during verification.
- Added initial failing tests for authenticated simulation API, invalid responses, payment labels and QR copy.
- RED: focused Vitest run: 4 expected failures, 26 pass (missing simulation API, old labels and copy).
- Added UI tests for default-off flag, confirmation warning, four shipment outcomes, refresh and VietQR retry.
- RED: staff order UI tests show 6 expected failures (simulation/retry controls absent), 52 pass.
- Implemented authenticated simulation response parsing, default-off flag helper, payment labels and QR copy; UI integration pending.
- Added guarded simulation action with outcome messages, manual confirmation label and VietQR-specific retry action.
- GREEN: four focused Vitest files, 88 tests passed; jsdom logged pre-existing `getComputedStyle` pseudo-element warnings.
- Found an existing second payment-status mapping in storefront/dashboard; added a test to ensure those views also use the single shared mapping.
- RED: storefront payment mapping test failed (`Unpaid` vs `Chờ thanh toán`); changed storefront alias to the central mapping and updated affected expectations.
- GREEN: storefront mapping and order detail focused tests — 44 passed.
- Added UI coverage for missing permission and simulator failure.
- Staff orders focused suite: 60 passed, including permission/error scenarios.
- Added backend placeholder `.env.example` and isolated demo guide with simulator and curl fallback; no secrets included.
- `npm.cmd run check` completed successfully: lint, antd lint, typecheck, CSS/encoding checks, and 1304 tests across 130 files passed. ESLint reported three warnings in unrelated existing files; jsdom emitted pseudo-element/navigation warnings.
- `npm.cmd run build` completed successfully; Next.js compiled and generated all 32 static pages. No backend suite was run.
- Browser/end-to-end demo not run: the existing backend development configuration can use shared data, and no isolated running demo environment was provided.

## Changed files

Frontend (`FE-DACN`):

- `.env.example`
- `src/lib/env.ts`
- `src/lib/constants/labels.ts` and `labels.test.ts`
- `src/features/orders/admin/api/staff-orders.api.ts` and `staff-orders.api.test.ts`
- `src/features/orders/admin/components/staff-orders-view.tsx` and `staff-orders-view.test.tsx`
- `src/features/orders/storefront/model/order-display.ts` and `order-display.test.ts`
- `src/features/orders/storefront/components/order-detail-view.test.tsx`
- `src/features/payments/storefront/components/vietqr-payment-modal.tsx` and `vietqr-payment-modal.test.tsx`

Backend repository (`DACN`):

- `.env.example`: empty placeholders, no credentials.
- `docs/admin/vietqr-ghn-demo.md`: isolated setup and operator instructions.
- `docs/admin/task-vietqr-frontend-result.md`: this record.

## Verification

- Focused API, labels, modal, and staff UI: **88 passed** before the additional tests.
- Storefront mapping and order details: **44 passed**.
- Updated staff UI suite: **60 passed**.
- `npm.cmd run check`: **passed**, including **1304 tests across 130 files**; ESLint reported three warnings in unrelated files, and jsdom reported pseudo-element/navigation warnings.
- `npm.cmd run build`: **passed**, Next.js compiled and generated 32 static pages.
- Full backend suite was not run as requested. No real GHN API, shared database, Git command or install was used.
- No live browser or end-to-end payment/booking demo was run; the browser behavior and real GHN sandbox integration remain unverified.

## Demo script

Use a dedicated isolated demo database and sandbox GHN account. The backend `dev` profile runs Flyway migrations and demo seed data; do not point it at shared or production data.

1. Privately configure the backend variables below, then start Spring Boot with `SPRING_PROFILES_ACTIVE=dev`. Use an authorized staff account with `order:update`; the simulator endpoint exists only in the dev profile.
2. Set `NEXT_PUBLIC_API_BASE_URL` and `NEXT_PUBLIC_ENABLE_PAYMENT_SIMULATOR=true` before starting or building the frontend. Next.js inlines public variables at build time; the UI flag is not an authorization boundary.
3. Create an order with VietQR and a GHN-supported delivery address. Display its dynamic QR. A real transfer is not needed for this simulation.
4. In staff Orders, choose the pending order, click **Simulate payment**, and confirm the warning. If GHN sandbox accepts the request, the payment is `CONFIRMED` and the list can show its GHN code; change the order filter from Pending to Confirmed if needed.
5. The backend's existing non-test auto-advance simulates `SHIPPING` after about 10 seconds and `COMPLETED` after about 30 seconds. These are simulated delivery updates, not proof of actual delivery.
6. If shipping fails, check the GHN sandbox for an existing order using the internal order ID before using **Retry shipment**. A timeout followed by retry can create duplicates.

**Webhook fallback** from a trusted operator PowerShell terminal:

```powershell
$headers = @{ "X-VietQR-Webhook-Token" = $env:VIETQR_WEBHOOK_SECRET }
$payload = @{ orderId = "<demo-order-id>"; amount = 100000; transactionId = "<unique-demo-transaction-id>" } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/v1/webhooks/vietqr" -ContentType "application/json" -Headers $headers -Body $payload
```

Use the exact order amount. Do not expose the secret in browser code, logs or demo recordings. For deployed demonstrations use a restricted non-production deployment with isolated data, sandbox credentials, TLS and controlled access; do not enable the dev profile on production. Disable the public flag and demo webhook secret after use.

## Environment variable names

- Backend: `SPRING_PROFILES_ACTIVE`, `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `JWT_SECRET`, `MAIL_USERNAME`, `MAIL_APP_PASSWORD`, `VIETQR_BANK_ID`, `VIETQR_ACCOUNT_NO`, `VIETQR_ACCOUNT_NAME`, `VIETQR_WEBHOOK_SECRET`, `GHN_BASE_URL`, `GHN_TOKEN`, `GHN_SHOP_ID`; optional incoming GHN callback: `GHN_WEBHOOK_SECRET`.
- Frontend: `NEXT_PUBLIC_API_BASE_URL`, `NEXT_PUBLIC_ENABLE_PAYMENT_SIMULATOR`; existing optional/site settings: `NEXT_PUBLIC_SITE_URL`, `NEXT_PUBLIC_GOOGLE_CLIENT_ID`, `NEXT_PUBLIC_SUPABASE_URL`, `NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY`.
- The placeholder backend `.env.example` is not automatically loaded by Spring Boot.

## Deviations and open problems

- The existing storefront/dashboard had a second payment status mapping, so its exported mapping now aliases the shared `src/lib/constants/labels.ts` mapping to meet the one-source requirement.
- No GHN sandbox, browser accessibility, responsive-layout or deployed-demo verification was performed. Full backend tests remain unverified as documented in `task-vietqr-backend-result.md`.
- The simulator is not bank verification. The public UI flag only hides the button; backend authorization and dev-profile isolation remain essential.
- A GHN timeout or database commit failure after successful remote creation can leave the result ambiguous and a retry can create a duplicate shipment. Check the sandbox manually before retrying.
