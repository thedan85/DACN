# Kết quả: VietQR webhook và tự động tạo vận đơn GHN

## Trạng thái: bị chặn trước khi triển khai

Đã đọc được thiết kế tại `DACN/docs/superpowers/specs/2026-12-03-vietqr-webhook-auto-ghn-design.md` theo đường dẫn người dùng cung cấp. Thông báo trước rằng file này không tồn tại không còn đúng; xin lỗi vì sự nhầm lẫn.

Đối chiếu thiết kế với code phát hiện các điểm không khớp bên dưới. Theo yêu cầu dừng khi thiết kế không khớp thực tế, chưa lập kế hoạch triển khai và chưa sửa code backend hoặc frontend.

## File đã thay đổi

- Tạo `DACN/docs/admin/task-vietqr-webhook-result.md`: ghi nhận vấn đề.

## Demo và cấu hình

Chưa có tính năng mới để demo; chưa xác định hoặc thay đổi các biến môi trường.

## Kiểm thử

Chưa chạy test vì chưa triển khai. Không gọi API GHN thật, không thay đổi dữ liệu và không chạy lệnh Git.

## Sai lệch và rủi ro cần giải quyết

1. **Khóa trong lúc gọi GHN:** `OrderService.shipOrder` dùng `@Transactional`, khóa đơn bằng `findWithLockByOrderId` rồi gọi `ghnClient.createOrder` trước khi transaction kết thúc (`OrderService.java:132–163`). Tách transaction thanh toán khỏi transaction vận chuyển không loại bỏ khóa trong lúc gọi HTTP, trái với nhận định rằng không giữ khóa DB khi gọi GHN.
2. **Kết quả tạo vận đơn không rõ ràng:** `GhnClient.createOrder` có tra cứu theo mã đơn khi phản hồi tạo đơn bị mất. Nếu tra cứu cũng không xác nhận được, nó ném `ShippingException`; lần gọi `shipOrder` sau vẫn có thể gửi POST tạo mới (`GhnClient.java:109–168`). Vì vậy không thể kết luận chỉ kiểm tra `ghnOrderCode` đã lưu là đủ bảo đảm không tạo trùng sau timeout hoặc lỗi commit.
3. **`ALREADY_SETTLED` không đồng nghĩa được phép giao:** `OrderLifecycleService.settleOnline` trả `ALREADY_SETTLED` cả khi payment đã `REFUND_REQUIRED` hoặc `REFUNDED` (`OrderLifecycleService.java:308–312`). Thiết kế mục 4.1 đề xuất gọi `shipOrder` cho mọi kết quả này; cần kiểm tra lại trạng thái thực tế và không giao đơn hoàn tiền hoặc không đủ điều kiện.
4. **Phương thức thanh toán:** `settleOnline` chỉ loại COD, không giới hạn riêng VIETQR (`OrderLifecycleService.java:296–300`). Webhook và simulator phải kiểm tra VIETQR trước settlement theo yêu cầu bổ sung.

Chưa kiểm chứng bằng test đồng thời hoặc test timeout, và chưa xác minh các bảo đảm thực tế của API GHN. Cần thống nhất cách xử lý các sai lệch này trước khi tiếp tục.
