# BÁO CÁO PHÂN TÍCH LỖI – FREEZE V3 / GHOST V3 / TELE V3

**Nguồn kiểm tra:** `desyncvpn-29-d-c-2026-17-39-27.zip`  
**SHA-256 ZIP:** `cffb98f2e2a424c70541f2c511dfccd2435cd7e813a87196a1fb9bc9a4f0e857`  
**Phạm vi:** Đọc mã nguồn Kotlin trong ZIP; không sửa source, không build APK, không cài đặt/chạy ứng dụng.

## Kết luận nhanh

Có các điểm logic trong source đủ để giải thích hiện tượng bật chế độ nhưng không tạo ra tác động như mong muốn. Nghiêm trọng nhất:

1. **GHOST V3 `shortCircuit=true` mặc định** có thể kết thúc xử lý TX trước khi TELE V3 được xét.
2. **TELE V3 MODE 1 mặc định** trả DROP cho packet TX không được đưa vào hàng đợi, kể cả packet không thuộc hai dải cổng enqueue.
3. **TELE V3 bị lệch ngưỡng payload:** cấu hình yêu cầu tối thiểu 25 byte nhưng bypass chung bỏ qua packet từ 1 đến 45 byte.
4. **DROP được ưu tiên hơn HOLD:** khi nhiều rule cùng tác động một packet, packet có thể bị loại trước khi vào hàng đợi giữ.
5. **FREEZE V3 có bộ lọc hẹp:** chỉ UDP RX, cổng nguồn từ 7000–10000 và kích thước payload nằm trong cửa sổ ngẫu nhiên.
6. **TUN chỉ route IPv4; parser chỉ đọc IPv4.** Lưu lượng IPv6 không được các chế độ này xử lý.
7. **TUN reader nuốt ngoại lệ và kết thúc im lặng**, nên service có thể vẫn báo chạy trong khi luồng đọc packet đã dừng.

---

## 1. Lỗi tương tác GHOST V3 → TELE V3

**Mức độ: Rất cao – có thể làm TELE không được chạy trên TX.**

**Bằng chứng source:**
- `app/src/main/java/com/example/model/Models.kt:423–435`
- `app/src/main/java/com/example/vpn/PacketShaperEngine.kt:122–140`
- `app/src/main/java/com/example/vpn/PacketShaperEngine.kt:282–304`

**Diễn biến:**
- GHOST V3 mặc định `shortCircuit = true`.
- Engine sắp xếp GHOST lên trước các nút khác.
- Với packet TX vượt qua các điều kiện bypass chung, GHOST trả kết quả DROP nếu payload nằm trong cửa sổ 55–205 byte.
- Nếu không khớp kích thước, GHOST vẫn trả PASS kèm `shortCircuit=true`.
- `evaluateButtons()` thấy cờ này và `return` ngay, không xét các rule phía sau, bao gồm TELE V3.

**Hậu quả:** Khi bật GHOST cùng TELE, phần lớn TX UDP không bị bypass có thể bị GHOST chiếm quyền xử lý; TELE không nhận được cơ hội đánh giá packet đó. Đây là xung đột trực tiếp trong luồng xử lý, không phải suy đoán về giao diện.

## 2. TELE V3 có thể DROP packet không được enqueue

**Mức độ: Rất cao – có thể làm mất lưu lượng thay vì giữ/phát lại.**

**Bằng chứng source:**
- `app/src/main/java/com/example/model/Models.kt:438–460`
- `app/src/main/java/com/example/vpn/PacketShaperEngine.kt:307–374`

**Diễn biến mặc định:**
- `teleMode = 1`.
- TELE chỉ enqueue TX khi đồng thời thỏa điều kiện cổng và heuristic không khớp.
- Nếu không enqueue, code chuyển sang `modeDrop`.
- Với MODE 1, `modeDrop` luôn là `true`.

**Hậu quả:** Packet TX đã qua các bypass chung nhưng không thuộc hai dải cổng enqueue, hoặc bị heuristic loại khỏi hàng đợi, sẽ bị DROP. Người dùng có thể thấy mạng/game bị mất packet, trong khi chức năng giữ/phát lại không được thực hiện cho packet đó.

## 3. TELE V3 lệch ngưỡng payload 25 B và bypass 45 B

**Mức độ: Cao – một phần lưu lượng không bao giờ vào nhánh TELE.**

**Bằng chứng source:**
- `Models.kt:444–454`
- `PacketShaperEngine.kt:274–280`
- `PacketShaperEngine.kt:326–339`

**Diễn biến:**
- Cấu hình TELE đặt `minPacketBytes = 25`.
- Cùng lúc đặt `bypassMinPayloadBytes = 45`.
- Bộ bypass chung chạy trước nhánh TELE và trả PASS với payload từ 1 đến 45 byte.

**Hậu quả:** Dù cấu hình ghi mức tối thiểu 25 byte, payload 25–45 byte vẫn bị bỏ qua trước khi TELE chạy. Ngưỡng hiệu lực thực tế của nhánh xử lý TX do đó bắt đầu từ 46 byte (ngoài các điều kiện khác).

## 4. Dải cổng TELE bị thu hẹp bởi bypass cổng chung

**Mức độ: Cao – cấu hình cổng và bypass tự chồng lấn.**

**Bằng chứng source:**
- `Models.kt:446–453`
- `PacketShaperEngine.kt:274–279`
- `PacketShaperEngine.kt:554–561`

**Diễn biến:**
- Dải enqueue thứ nhất: `10000–10030`.
- Bypass cổng chung bao gồm `7000–10005`.
- Bypass được kiểm tra trước nhánh enqueue.

**Hậu quả:** Cổng `10000–10005` trong dải TELE khai báo không thể vào enqueue vì bị bypass trước. Dải thứ nhất có hiệu lực thực tế chỉ còn `10006–10030`.

## 5. DROP thắng HOLD khi nhiều chế độ xử lý cùng packet

**Mức độ: Cao – có thể làm FREEZE/TELE không giữ được packet.**

**Bằng chứng source:**
- `PacketShaperEngine.kt:181–232`
- `DesyncVpnService.kt:599–659`
- `DesyncVpnService.kt:776–831`

**Diễn biến:**
- `stackEffects` mặc định là `true` (`Models.kt:169`).
- Engine có thể tổng hợp `anyDrop=true` đồng thời `anyHold=true`.
- Kết quả cuối cùng đặt `drop=true` nếu có bất kỳ rule nào yêu cầu DROP.
- Cả TX reader và RX writer đều kiểm tra DROP trước HOLD; gặp DROP thì bỏ packet ngay.

**Hậu quả:** Nếu một chế độ muốn giữ packet nhưng một chế độ khác đánh dấu DROP trên cùng packet, DROP thắng và packet không được đưa vào hàng đợi giữ. Ví dụ có thể xảy ra giữa TELE và FREEZE trên RX hoặc giữa GHOST/TELE trong các cấu hình không short-circuit.

## 6. FREEZE V3 có điều kiện khớp hẹp

**Mức độ: Cao – có thể bật nhưng không bắt được packet game.**

**Bằng chứng source:**
- `Models.kt:405–421`
- `PacketShaperEngine.kt:256–280`
- `PacketShaperEngine.kt:377–388`
- `PacketShaperEngine.kt:564–575`

**Điều kiện mặc định:**
- UDP.
- Chiều DOWNLINK_RX.
- Remote port (với RX là cổng nguồn) từ `7000–10000`.
- Payload dùng độ dài payload, không phải tổng kích thước IP.
- Kích thước kiểm tra bằng biên nghiêm ngặt và jitter ngẫu nhiên: biên dưới cơ sở 20 cộng 0–9; biên trên cơ sở 450 cộng 0–49; packet phải lớn hơn biên dưới và nhỏ hơn biên trên.

**Hậu quả:** Packet sai chiều, sai protocol, sai port hoặc ngoài cửa sổ kích thước đều PASS. Nút ON không có nghĩa mọi packet game sẽ bị FREEZE.

## 7. Cả ba preset V3 mặc định chỉ lọc UDP; IPv6 không được route vào TUN

**Mức độ: Cao nếu game đang dùng lưu lượng IPv6 hoặc TCP.**

**Bằng chứng source:**
- `Models.kt:405–460`: cả ba preset đặt `protocolFilter = UDP`.
- `DesyncVpnService.kt:159–174`: VPN builder chỉ thêm route `0.0.0.0/0`.
- `DesyncVpnService.kt:608–619`: TUN reader gọi `IpPacketUtils.parseIpv4()`.
- `IpPacketUtils.kt:54–61`: parser trả null nếu IP version khác 4.

**Hậu quả:** Các preset FREEZE/GHOST/TELE mặc định bỏ qua TCP. Lưu lượng IPv6 không được route vào TUN theo cấu hình hiện tại; parser cũng không phân tích IPv6. Nếu game sử dụng một trong các loại lưu lượng này, chế độ sẽ không tác động lên chúng.

**Lưu ý chính xác:** Engine có enum protocol filter cho TCP/ICMP/ALL, nhưng ba preset V3 được tạo mặc định là UDP. Vì vậy kết luận UDP ở đây áp dụng cho cấu hình mặc định của ba chế độ, không phải giới hạn tuyệt đối của toàn bộ engine.

## 8. TUN reader có thể dừng im lặng khi gặp exception

**Mức độ: Cao về vận hành/khả năng chẩn đoán.**

**Bằng chứng source:** `DesyncVpnService.kt:599–665`.

**Diễn biến:** `runTunReader()` bắt `IOException` và `Exception` nhưng không log, không cập nhật trạng thái lỗi, không khởi chạy lại vòng đọc.

**Hậu quả:** Nếu có exception khác ngoài tình huống đóng TUN khi stop, vòng đọc có thể kết thúc mà không có thông báo rõ ràng. Người dùng có thể thấy VPN vẫn báo chạy nhưng packet không còn đi qua engine.

---

## 9. Các điều kiện phụ cần kiểm tra khi tái hiện

1. **VPN service phải đang chạy:** `MainViewModel.toggleButton()` (`MainViewModel.kt:175–183`) chỉ thay đổi `DesyncButtonItem.enabled` và lưu danh sách. Nó không gọi `startVpnService()` (`MainViewModel.kt:366–388`). Bật riêng nút chế độ khi VPN service đang tắt sẽ không tạo luồng xử lý packet.
2. **Hai cờ enabled phải đúng:** Engine lọc nút bằng `DesyncButtonItem.enabled` (`PacketShaperEngine.kt:69`), sau đó `evaluateSingle()` còn kiểm tra `config.enabled` (`PacketShaperEngine.kt:254`). `DesyncConfig.enabled` mặc định là true (`Models.kt:117`), nên đây là điều kiện cần xác minh trên dữ liệu lưu thực tế, không khẳng định là lỗi luôn xảy ra.
3. **Migration cấu hình:** `PreferencesRepository.kt:42–49` trả cấu hình mặc định nếu cờ migration chưa bật hoặc dữ liệu nút trống; `MainViewModel.kt:129–133` gọi đọc rồi đánh dấu migrated. Có rủi ro dùng bộ nút mặc định thay cấu hình tùy chỉnh trong trường hợp dữ liệu cũ chưa được đánh dấu migration. Cần dữ liệu DataStore thực tế để xác nhận có xảy ra trên thiết bị hay không.

## 10. Những gì chưa được xác minh

- Chưa có logcat từ thiết bị khi bật từng chế độ.
- Chưa có DataStore/config thực tế của người dùng.
- Chưa build hoặc chạy APK từ ZIP.
- Chưa đo được packet game thực tế đang dùng protocol, port và payload nào.
- Chưa có kiểm thử riêng cho `PacketShaperEngine`; trong thư mục test hiện chỉ thấy `ExampleRobolectricTest.kt` và `ExampleUnitTest.kt`, không thấy test chuyên biệt cho ba chế độ.

Do đó, báo cáo xác định **lỗi logic và điều kiện có khả năng gây ra hiện tượng**, nhưng chưa kết luận lỗi nào là nguyên nhân duy nhất trên thiết bị cụ thể.

## 11. Thứ tự xử lý đề xuất (chưa áp dụng)

1. Xử lý xung đột short-circuit của GHOST với TELE.
2. Rà soát nhánh MODE 1 của TELE để tránh DROP ngoài ý muốn khi không enqueue.
3. Đồng bộ ngưỡng payload và bypass của TELE.
4. Xử lý xung đột DROP/HOLD khi stack nhiều chế độ.
5. Đối chiếu điều kiện FREEZE với lưu lượng thực tế.
6. Bổ sung log lỗi và trạng thái phục hồi cho TUN reader.
7. Xác minh nhu cầu hỗ trợ TCP/IPv6 trước khi thay đổi phạm vi giao thức.

**Trạng thái:** Báo cáo phân tích tĩnh. Không có thay đổi nào được áp dụng vào mã nguồn.
