# VietQR webhook + GHN: backend

## Tiến độ

- Bổ sung barrier trong test đồng thời để cả hai callback đọc trạng thái trước khi book; yêu cầu một `CREATED` và một `ALREADY_BOOKED`.
- Lần test đầu bị lỗi fixture Mockito do repository là interface trừu tượng; dùng snapshot đọc thật trước barrier thay cho `callRealMethod`.
- Test đỏ tái hiện hai kết quả `CREATED` dù GHN chỉ được gọi một lần. Đã bổ sung kết quả booking dưới cùng khóa order; API ship thủ công vẫn trả `OrderResponse` như cũ.
- Test sau sửa: `mvnw.cmd "-Dtest=VietQrWebhookConcurrencyTest,VietQrWebhookServiceTest,StaffOrderServiceTest" test` — 32 pass, 0 fail/error/skip. Callback đồng thời nhận chính xác một `CREATED`, một `ALREADY_BOOKED`; GHN mock được gọi một lần.
- Tiếp tục: thêm test yêu cầu `ALREADY_BOOKED` khi order `SHIPPING`/`COMPLETED` đã có mã, và `SKIPPED` cho payment hoàn tiền dù có mã.
- Test đỏ: 9 test, 1 failure do `SHIPPING` trả `SKIPPED`; đã đổi thứ tự kiểm tra: payment không `CONFIRMED` trước, rồi mã vận đơn, cuối cùng trạng thái order.
- Test sau sửa: `mvnw.cmd "-Dtest=VietQrWebhookServiceTest,VietQrWebhookControllerTest,DevPaymentSimulatorControllerTest,GhnClientTest,GhnConfigTest,VietQrWebhookConcurrencyTest" test` — 30 pass, 0 lỗi; dùng H2 và GHN mock. Đã đồng bộ bảng trạng thái trong thiết kế.
- Đã đọc kết quả trước và kế hoạch. Quyết định mới: webhook lặp được phép thử ship lại; không có worker tự retry.
- Kiểm tra code: GHN request đã gửi `client_order_code = orderId`; `GhnClientTest` đã có các ca timeout/tra cứu bằng mock. Cần bổ sung kiểm chứng callback trùng và quyền simulator.
- Đã thêm test simulator lấy số tiền từ database (mock repository), transaction ID không rỗng; thêm test HTTP về quyền và profile `test` không có simulator.
- Test tập trung simulator + security: 4 pass, 0 lỗi; log xác nhận H2 in-memory và GHN mock.
- Đã thêm test callback tuần tự/đồng thời: H2 test profile, settlement và GHN mock, kiểm tra chỉ một lần tạo vận đơn.
- Lần đầu chạy concurrency: 1 pass, 1 lỗi fixture vì product slug `p` trùng giữa hai test không rollback; đã đổi tên sản phẩm theo UUID, chưa chạy lại.
- Chạy lại `VietQrWebhookConcurrencyTest`: 2 pass; callback tuần tự/đồng thời chỉ gọi GHN mock một lần trong trường hợp booking thành công. Settlement trong test này là mock.
- Đã thêm test retry khi webhook lặp, không ship khi đã có mã, và xác nhận payload `client_order_code` ngay trong tình huống GHN timeout.
- Chưa thể coi full backend suite là an toàn: có test kết nối `TEST_POSTGRES_URL`, Testcontainers và cấu hình mặc định Redis/RabbitMQ/mail. Cần kiểm tra ranh giới môi trường trước khi cân nhắc chạy.
- Đã cập nhật thiết kế: `SKIPPED`, chỉ VIETQR, đọc lại trạng thái, retry webhook và rủi ro vận đơn trùng sau kết quả GHN không rõ.
- Chạy gộp test webhook, simulator, GHN và hai test security: 30 pass, 0 fail/error/skip. Test callback đồng thời chỉ mô phỏng settlement đã hoàn tất; chưa chứng minh cạnh tranh settlement thật trên PostgreSQL.
- Bổ sung test HTTP chạy đồng thời profile `dev,test`, ép H2 in-memory và mock GHN: kiểm tra quyền ngay khi simulator được bật.
- `DevPaymentSimulatorSecurityTest`: 2 pass, xác nhận 403 khi thiếu quyền và đường dẫn hợp lệ dùng shared service với quyền `order:update`.
- Mở rộng test retry để kiểm tra cả cùng transaction ID và transaction ID mới sau lỗi vận chuyển.
- Chạy `VietQrWebhookServiceTest,GhnClientTest`: 22 pass, 0 lỗi; timeout dùng MockRestServiceServer.
- Không chạy full suite: `CustomerOrderSearchPostgresTest` khai báo Testcontainers image `postgres:17-alpine`, các test PostgreSQL khác đọc `TEST_POSTGRES_URL`; chưa xác nhận toàn bộ external service đều mock. Không kéo image/cài dịch vụ hoặc kết nối DB ngoài phạm vi.

## File thay đổi

Phần backend đã có từ phiên trước:

- `src/main/java/com/project/dacn/dto/request/payment/VietQrWebhookRequest.java`
- `src/main/java/com/project/dacn/integration/payment/vietqr/VietQrWebhookService.java`
- `src/main/java/com/project/dacn/integration/payment/vietqr/VietQrWebhookController.java`
- `src/main/java/com/project/dacn/integration/payment/vietqr/VietQrProperties.java`
- `src/main/java/com/project/dacn/controller/order/DevPaymentSimulatorController.java`
- `src/main/java/com/project/dacn/config/SecurityConfig.java`
- `src/main/java/com/project/dacn/service/order/OrderService.java` (bổ sung kết quả booking dưới khóa; giữ nguyên response API ship thủ công)
- `src/main/resources/application.yml`
- `src/test/java/com/project/dacn/VietQrWebhookControllerTest.java`

Bổ sung hoặc sửa trong phiên này:

- `src/test/java/com/project/dacn/DevPaymentSimulatorControllerTest.java`
- `src/test/java/com/project/dacn/DevPaymentSimulatorSecurityTest.java`
- `src/test/java/com/project/dacn/SecurityRulesIntegrationTest.java`
- `src/test/java/com/project/dacn/VietQrWebhookServiceTest.java`
- `src/test/java/com/project/dacn/VietQrWebhookConcurrencyTest.java`
- `src/test/java/com/project/dacn/GhnClientTest.java`
- `docs/superpowers/specs/2026-12-03-vietqr-webhook-auto-ghn-design.md`
- `docs/admin/task-vietqr-backend-result.md`

## Sai lệch và giới hạn

- Theo quyết định mới, callback lặp có thể kích hoạt lại việc tạo vận đơn khi payment và order `CONFIRMED` và chưa có mã; không có worker retry tự động. Điều này thay thế cách hiểu cũ “chỉ retry thủ công”.
- Để phân biệt kết quả callback đồng thời, `OrderService` bổ sung `shipOrderWithOutcome`; đây là thay đổi có giới hạn đối với `shipOrder` theo yêu cầu sửa race, không thay đổi contract endpoint ship thủ công hoặc thời gian giữ khóa.
- `GhnClient` gửi `client_order_code` bằng mã đơn và tra cứu khi kết quả tạo không rõ. Nếu GHN đã tạo nhưng tra cứu thất bại, hoặc DB commit thất bại, lần callback sau vẫn có thể tạo trùng: đây là giới hạn đã chấp nhận cho demo. Cần kiểm tra GHN trước khi gửi lại.
- Hai callback đồng thời được kiểm thử trên H2 với settlement mock và GHN mock; chưa kiểm chứng trên PostgreSQL hoặc với giao dịch settlement thật. Không khẳng định kiểm thử này chứng minh mọi trường hợp mất phản hồi/commit.
- `shipOrder` giữ khóa đơn khi gọi GHN; timeout kết nối 3 giây, đọc 10 giây. Không refactor trong phạm vi này.
- Lần chạy Maven ở phiên trước từng gặp lỗi truy cập class trong `target/classes`; chạy lại thành công, nguyên nhân chưa xác định. Không gặp lại trong các lần chạy phiên này.
- Callback giả lập không xác nhận tiền thực tế; secret phải được giữ ở backend. Simulator chỉ tồn tại trong profile `dev` và yêu cầu `ORDER_UPDATE`.
- Không có kết quả full suite vì điều kiện an toàn chưa được chứng minh; không gọi GHN thật, không dùng DB chia sẻ, không chạy Git.

## Phần frontend còn lại

- Thêm `Simulate payment` (chỉ khi backend cho phép), giữ xác nhận thủ công.
- Với VietQR đã thanh toán và chưa có mã, hiển thị `Retry shipment`; giữ `Ship with GHN` cho COD/phương thức khác.
- Cập nhật nhãn trạng thái thanh toán, nội dung modal, API client và các test frontend theo kế hoạch; chưa thay đổi frontend trong phiên này.
