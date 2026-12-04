# VietQR and GHN demonstration

**Use a dedicated, isolated demo database and GHN sandbox shop.** The `dev` profile enables Flyway migrations and demo seeding; never point it at a shared or production database. Automatic confirmation is a simulation: it does not verify a bank transfer, and simulated completion does not mean the parcel was delivered. Do not use this mode for real orders.

1. Privately configure backend `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `JWT_SECRET`, `MAIL_USERNAME`, `MAIL_APP_PASSWORD`, `VIETQR_BANK_ID`, `VIETQR_ACCOUNT_NO`, `VIETQR_ACCOUNT_NAME`, `VIETQR_WEBHOOK_SECRET`, `GHN_BASE_URL`, `GHN_TOKEN` and `GHN_SHOP_ID`. Use sandbox GHN credentials and a strong demo-only webhook secret. `GHN_WEBHOOK_SECRET` is optional for incoming GHN status callbacks. The example file contains no credentials and is not automatically loaded by Spring.
2. For the demonstration only, set `VIETQR_AUTO_CONFIRM_ENABLED=true`, `VIETQR_AUTO_CONFIRM_DELAY_SECONDS=2` and `VIETQR_AUTO_COMPLETE_AFTER_SHIP=true`. The feature is disabled by default and works in any Spring profile, including `prod` when explicitly enabled; that does **not** make it safe for production data. The delay has a minimum of two seconds. Keep `GHN_AUTO_ADVANCE_ENABLED=false` to prevent the old timed simulator from running.
3. Start the backend against the isolated database. Configure frontend `NEXT_PUBLIC_API_BASE_URL`; no simulator UI flag or webhook secret is needed in the browser. The legacy simulator endpoint remains limited to `dev`, while the automatic job is independent of profile.
4. Create a VietQR order with a GHN-supported address and open the QR. No transfer is required. The worker uses the payment creation time, not the time the QR was opened, so an eligible order can be confirmed before the QR is displayed. The modal checks the existing order API every two seconds and shows confirmation when received.
5. The worker invokes the same settlement and GHN-booking path as the webhook with transaction ID `AUTO_DEMO_<order-id>`. After successful or already-existing booking, the default demo setting immediately completes an eligible order through the lifecycle event path. Set `VIETQR_AUTO_COMPLETE_AFTER_SHIP=false` to leave completion to later shipping events.
6. Reload the admin Orders list to see payment status, completed status and GHN code. Its order actions are read-only; View opens details. Existing notification-based refresh may update it sooner.
7. If sandbox creation fails, payment remains confirmed and is not automatically retried by this job. Before any manual or webhook retry, check the GHN sandbox using the internal order ID as client code: a lost response can otherwise lead to a duplicate booking. A repeated webhook can reattempt booking, but does not trigger demo auto-completion.
8. After the demo, disable `VIETQR_AUTO_CONFIRM_ENABLED`, remove demo secrets and stop the isolated environment. The older timed GHN simulator is separately opt-in via `GHN_AUTO_ADVANCE_ENABLED=true`.

The demo settlement rechecks pending state and expiry under the lifecycle lock, so cancellation or expiry winning that lock does not create simulated refund evidence. Real webhook handling remains unchanged.

## GHN callbacks after simulated completion

The existing real webhook behavior is unchanged. For a completed order, SHIPPING and CANCELLED are ignored and DELIVERED is idempotent. A GHN RETURNED event can still change it to CANCELLED and restore stock. Simulated completion therefore must not be mistaken for real fulfillment.

## Curl fallback

In a trusted operator terminal, with the secret injected through environment variables and never shown in a recording, call the backend webhook using a test order and its exact amount:

```powershell
$headers = @{ "X-VietQR-Webhook-Token" = $env:VIETQR_WEBHOOK_SECRET }
$payload = @{ orderId = "<demo-order-id>"; amount = 100000; transactionId = "<unique-demo-transaction-id>" } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/v1/webhooks/vietqr" -ContentType "application/json" -Headers $headers -Body $payload
```

The `amount` must match the order. Keep the secret out of source, terminal recordings, browser code and logs. For a deployed demonstration, use a restricted non-production deployment, isolated data, GHN sandbox, TLS, controlled network access, an authorized staff account and demo-only secrets; disable the public simulator flag and webhook secret afterwards. Do not activate `dev` on a production deployment.
