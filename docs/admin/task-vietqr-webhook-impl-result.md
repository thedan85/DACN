# VietQR webhook + GHN: kết quả triển khai dở dang

## Trạng thái

**Chưa hoàn thành; không triển khai hoặc dùng để demo.** Task 1 và Task 2 mới có implementation và một phần test; các kiểm tra bảo mật, đồng thời và toàn bộ frontend chưa hoàn tất.

## File đã thay đổi

- `docs/superpowers/specs/2026-12-03-vietqr-webhook-auto-ghn-design.md`: sửa mô tả khóa khi gọi GHN.
- `src/main/java/com/project/dacn/dto/request/payment/VietQrWebhookRequest.java`
- `src/main/java/com/project/dacn/integration/payment/vietqr/VietQrWebhookService.java`
- `src/main/java/com/project/dacn/integration/payment/vietqr/VietQrWebhookController.java`
- `src/main/java/com/project/dacn/integration/payment/vietqr/VietQrProperties.java`
- `src/main/java/com/project/dacn/controller/order/DevPaymentSimulatorController.java`
- `src/main/java/com/project/dacn/config/SecurityConfig.java`
- `src/main/resources/application.yml`
- `src/test/java/com/project/dacn/VietQrWebhookServiceTest.java`
- `src/test/java/com/project/dacn/VietQrWebhookControllerTest.java`
- `src/test/java/com/project/dacn/DevPaymentSimulatorControllerTest.java`
- File kết quả này.

## Kết quả kiểm thử thực tế

- `mvnw.cmd "-Dtest=VietQrWebhookServiceTest,VietQrWebhookControllerTest" test`: 6 test pass, 0 lỗi.
- `mvnw.cmd "-Dtest=DevPaymentSimulatorControllerTest,GhnClientTest,GhnConfigTest" test`: 17 test pass, 0 lỗi; GHN được mock trong các test.
- Một lần biên dịch trước đó thất bại do các class được sinh trong `target/classes` không truy cập được; lần chạy sau thành công. Nguyên nhân chưa được xác nhận.
- Chưa chạy test đầy đủ, build frontend, test phân quyền/profile simulator, kiểm thử webhook đồng thời hoặc end-to-end.

## Demo và biến môi trường

Chưa có hướng dẫn demo được kiểm chứng vì chức năng chưa hoàn thành. Biến dự kiến: `VIETQR_BANK_ID`, `VIETQR_ACCOUNT_NO`, `VIETQR_ACCOUNT_NAME`, `VIETQR_WEBHOOK_SECRET`, `GHN_BASE_URL`, `GHN_TOKEN`, `GHN_SHOP_ID`. Simulator được khai báo chỉ ở profile `dev`; chưa kiểm thử tích hợp điều kiện này. Không đưa secret vào trình duyệt. Webhook giả lập không chứng minh đã nhận tiền thật.

## Việc còn lại và rủi ro

- Hoàn thành test Task 1 và Task 2, đặc biệt quyền `ORDER_UPDATE`, profile, gọi lặp đồng thời và giao dịch khi GHN thất bại.
- **Chưa đảm bảo chỉ retry thủ công:** code hiện tại có thể thử tạo vận đơn lại khi webhook lặp và đơn chưa có mã GHN. Cần sửa và kiểm thử trước khi sử dụng.
- Kiểm tra lỗi phản hồi GHN không rõ kết quả và lỗi commit sau khi GHN đã tạo vận đơn; có nguy cơ vận đơn trùng.
- Hoàn thành giao diện, cập nhật ví dụ cấu hình và tài liệu demo, sau đó chạy các kiểm tra theo kế hoạch.
- Cập nhật phần còn lại của thiết kế để phản ánh `SKIPPED`, kiểm tra VIETQR và giới hạn đã chấp nhận.
