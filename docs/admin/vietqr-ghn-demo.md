# VietQR and GHN demonstration

**Use a dedicated, isolated demo database and GHN sandbox shop.** The `dev` profile enables Flyway migrations and demo seeding; never point it at a shared or production database without authorization. Simulated confirmation is not evidence of a bank transfer. The simulator and webhook must not be exposed on a production system.

1. Privately configure backend `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `JWT_SECRET`, `MAIL_USERNAME`, `MAIL_APP_PASSWORD`, `VIETQR_BANK_ID`, `VIETQR_ACCOUNT_NO`, `VIETQR_ACCOUNT_NAME`, `VIETQR_WEBHOOK_SECRET`, `GHN_BASE_URL`, `GHN_TOKEN` and `GHN_SHOP_ID`. Use sandbox GHN credentials and a strong demo-only webhook secret. `GHN_WEBHOOK_SECRET` is optional for incoming GHN status callbacks. The example file contains no credentials and is not automatically loaded by Spring.
2. Start the backend against that isolated database with `SPRING_PROFILES_ACTIVE=dev`. The `dev` profile is required for the simulator endpoint; staff must have `order:update`.
3. Configure frontend `NEXT_PUBLIC_API_BASE_URL` and set `NEXT_PUBLIC_ENABLE_PAYMENT_SIMULATOR=true` before starting/building the frontend. This flag is public and build-time-inlined by Next.js; it is not an authorization control. Never set a webhook secret in the frontend. For Google login or realtime, use the existing optional `NEXT_PUBLIC_GOOGLE_CLIENT_ID`, `NEXT_PUBLIC_SUPABASE_URL` and `NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY` configuration.
4. In the storefront, create a VietQR order with GHN-supported address and display its dynamic QR. No real transfer is required for the simulator.
5. As authorized staff in Orders, select the pending order and click **Simulate payment**. Read the warning and confirm. Refresh or inspect the order list: payment becomes `CONFIRMED` and, if sandbox booking succeeds, the GHN code appears. Switch the order filter to see the confirmed order.
6. In the current backend, `GhnAutoAdvanceService` simulates `SHIPPING` after approximately 10 seconds and `COMPLETED` after approximately 30 seconds outside the `test` profile. These events are simulated and are not proof of actual delivery.
7. If sandbox creation fails, payment remains confirmed. Check the GHN sandbox for an existing booking by the order's client code before selecting **Retry shipment**: a lost response can otherwise cause duplicate bookings. There is no automatic retry worker, although a repeated webhook can trigger another attempt.

## Curl fallback

In a trusted operator terminal, with the secret injected through environment variables and never shown in a recording, call the backend webhook using a test order and its exact amount:

```powershell
$headers = @{ "X-VietQR-Webhook-Token" = $env:VIETQR_WEBHOOK_SECRET }
$payload = @{ orderId = "<demo-order-id>"; amount = 100000; transactionId = "<unique-demo-transaction-id>" } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/v1/webhooks/vietqr" -ContentType "application/json" -Headers $headers -Body $payload
```

The `amount` must match the order. Keep the secret out of source, terminal recordings, browser code and logs. For a deployed demonstration, use a restricted non-production deployment, isolated data, GHN sandbox, TLS, controlled network access, an authorized staff account and demo-only secrets; disable the public simulator flag and webhook secret afterwards. Do not activate `dev` on a production deployment.
