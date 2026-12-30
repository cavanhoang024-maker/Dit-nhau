# NinjaLag Crack.apk — Core Static Analysis

**Phạm vi:** `MyVpnService` và các lớp lồng được gọi trong đường xử lý VPN/UDP, tập trung FREEZE, GHOST, TELE và các nhánh phụ có thể làm thay đổi kết quả của ba chế độ.

**APK SHA-256:** `038c4bca178eb468c9ebdb4cbd2182278b5627baf7bb8b6830b276dd08312573`  
**DEX trọng tâm:** `classes2.dex`  
**Lớp lõi:** `com.ponie.delayx.MyVpnService`

> Đây là tái dựng tĩnh từ DEX và chỉ số method/code offset, không phải mã nguồn Kotlin/Java nguyên bản đã được khôi phục. APK không được chạy, không có endpoint nào được kết nối, và không có tệp APK nào bị sửa.

---

## 1. Kết luận lõi

1. Ứng dụng dựng một Android `VpnService`, đọc IPv4 packet từ TUN, tự phân nhánh UDP/TCP/ICMP rồi gửi UDP payload qua `DatagramChannel` được `protect()`.
2. FREEZE chủ yếu tác động chiều **máy chủ → game**: buffer các UDP datagram nhận về, dựng lại IPv4/UDP packet rồi chỉ ghi vào TUN khi worker xả buffer.
3. GHOST tác động chiều **game → máy chủ**, lọc theo kích thước payload. Khi GHOST bật, cả packet không khớp điều kiện drop cũng được forward ngay và thoát khỏi chuỗi Jitter/TELE phía sau.
4. TELE là một cơ chế **hai chiều**: chiều vào có thể drop theo heuristic một byte; chiều ra có thể buffer một số payload rồi drop/forward tùy MODE; khi tắt, worker gửi lại một phần payload đã lưu.
5. `_teleBuf` được TELE và JitterInfinity dùng chung. Đây là điểm tương tác trạng thái quan trọng.
6. `isMovementPacket()` thực tế trả `true` khi byte tại `offset + 4` **≤ 15**, trả `false` khi byte **> 15**. Đây là chiều điều kiện được xác minh trực tiếp từ nhánh DEX; một nhận định sơ bộ trước đó đã đảo chiều và cần bỏ.

---

## 2. Kiến trúc VPN và cấu hình runtime

### 2.1. Tạo giao diện VPN — `MyVpnService.run()`

Các lệnh Builder được tìm thấy trong DEX:

| Thuộc tính | Giá trị / hành vi |
|---|---|
| Session name | Chuỗi có thành phần random và timestamp |
| Địa chỉ TUN | Dạng `172.<16..31>.0.<2..254>/24` |
| Route | `0.0.0.0/0` |
| MTU | `1350` |
| Blocking | `setBlocking(true)` |
| Allowed applications | `com.dts.freefireth`, `com.garena.game.ffi`, `com.dts.freefiremax` |

`addAllowedApplication()` được gọi ba lần cho ba package trên. Vì vậy không nên diễn giải route mặc định `/0` là toàn bộ ứng dụng trên thiết bị đều bị VPN bắt. Ở cấu hình per-app này, danh sách package được chỉ định mới là phạm vi ứng dụng được đưa vào VPN.

### 2.2. Đường đọc packet từ TUN — `loop()`

- Mở `FileInputStream` và `FileOutputStream` trên `ParcelFileDescriptor` của TUN.
- Tạo `FileChannel` đọc/ghi.
- Dùng buffer trực tiếp và mảng byte kích thước `65536`.
- Chỉ chuyển tiếp xử lý khi IPv4 version = 4 và packet đủ tối thiểu 20 byte.
- Gọi `handleIPv4Packet(data, len, tunOutChannel)`.

### 2.3. Phân nhánh IP

`isWhitelistedIp(int)` kiểm tra:

```text
(ip & 0xFFFFFF00) == 0x6794CA00
```

Tương ứng subnet `103.148.202.0/24`.

Trong `handleIPv4Packet()`, khi source IP **hoặc** destination IP thuộc subnet này, packet đi nhánh xử lý riêng và UDP được forward trực tiếp, không chạy chuỗi GHOST/Jitter/TELE. Ba chế độ nằm trong nhánh IPv4/UDP thông thường khi cả hai đầu không thuộc subnet đó.

`isBlockedIp(int)` hiện trả hằng `false`. `initAntiBanIps()` chỉ `clear()` `blockedIpMap`; do đó không thấy danh sách IP bị chặn có hiệu lực qua hai hàm này. Không suy rộng kết luận đó sang mọi chức năng khác của APK.

### 2.4. Socket UDP và session map — `getSE()`

- Session được tra trong `ConcurrentHashMap` bằng khóa ghép từ địa chỉ/cổng của luồng.
- Nếu chưa có session mở, tạo `DatagramChannel` mới.
- Chọn cổng local ngẫu nhiên trong miền `1024..65535`; nếu bind theo cổng random thất bại, có nhánh fallback bind địa chỉ null để hệ điều hành cấp cổng.
- Gọi `VpnService.protect(socket)` để socket UDP không bị vòng ngược vào chính VPN TUN.
- Cấu hình socket buffer từ các pool tĩnh:
  - `_RBUF_POOL = [16 MiB, 4 MiB, 8 MiB]`
  - `_SBUF_POOL = [2 MiB]`
  - `_SO_TIMEOUT_POOL = [15000, 20000, 10000]` ms
- `setTrafficClass(24)`.
- Lưu `SE` vào map và đưa `RecvRunnable` vào executor `pool`.

Constructor và `applyRuntimeOptimizations()` cũng đặt `_cachedRbuf = 8 MiB`, `_cachedSbuf = 4 MiB`, `_burstMax = 64`. Tuy nhiên `getSE()` lấy giá trị trực tiếp từ các mảng static nói trên, không đọc ba field cached đó trong đường code đã truy vết. Vì vậy chưa có bằng chứng các field cached này thực sự điều khiển socket buffer.

---

## 3. Sơ đồ xử lý packet thực tế

### 3.1. Chiều game → máy chủ

```text
TUN read
  └─ loop()
      └─ handleIPv4Packet()
          ├─ kiểm tra IPv4, IHL, protocol
          ├─ kiểm tra isBlockedIp()                 [hiện luôn false]
          ├─ kiểm tra subnet 103.148.202.0/24
          │    └─ nếu một đầu thuộc subnet: UDP forward riêng, bỏ qua modes
          └─ nhánh IPv4/UDP thông thường
               ├─ parse source port / dest port / UDP length
               ├─ cổng 7000..10005, 53, 80, 443: đường bypass trực tiếp
               ├─ payload dài 1..45 byte: forward trực tiếp
               ├─ GHOST
               │    ├─ 55..205: drop
               │    └─ ngoài khoảng: forward ngay + return
               ├─ Jitter (đường phụ, dùng chung _teleBuf)
               ├─ TELE
               │    ├─ heuristic byte thứ 5
               │    ├─ enqueue có điều kiện
               │    ├─ MODE drop/random drop
               │    └─ forward nếu không bị drop
               └─ forwardUdpPacketDirect()
                    └─ getSE() → DatagramChannel.send(raw UDP payload)
```

### 3.2. Chiều máy chủ → game

```text
DatagramChannel.receive()
  └─ RecvRunnable.run()
      ├─ xác định địa chỉ remote
      ├─ kiểm tra isBlockedIp()                 [hiện luôn false]
      ├─ kiểm tra local/remote endpoint
      ├─ guard đếm packet trong cửa sổ 1 giây
      ├─ guard 5 giây sau khi bật FREEZE
      ├─ nếu TELE a4 bật:
      │    └─ isMovementPacket()==true: drop
      ├─ nếu remote port 7000..10000, FREEZE bật,
      │  và shouldFreezeDropPacket()==true:
      │    └─ mkPkt() → _freezeBuf → drop khỏi đường vào TUN
      └─ nếu không:
           └─ mkPkt() → writeTunSafe() → game nhận packet
```

---

## 4. FREEZE — phân tích lõi

### 4.1. Điều khiển trạng thái

Action trong `onStartCommand()`:

- Action string: `com.kimquynh.dev.md.f1`.
- Nếu Intent có extra `enabled`, dùng đúng boolean đó.
- Nếu không có extra, tự đảo trạng thái `freeze`.
- Khi `freeze = true`: ghi `unfreeze = currentTimeMillis()` rồi gọi `_flushFreezeBuffer()`.
- Khi `freeze = false`: gọi `_freezeBuf.clear()`.
- Sau đó broadcast trạng thái qua `m_bcs()`.

Tên field `unfreeze` hơi ngược nghĩa: bytecode ghi timestamp của nó lúc **bật** FREEZE.

### 4.2. Bộ lọc kích thước

`shouldFreezeDropPacket(int len)` lấy SharedPreferences `cfg`:

```text
baseLo = getInt("fdm_n", 20)
baseHi = getInt("fdm_x", 450)
lo = baseLo + random.nextInt(10)     // [baseLo, baseLo+9]
hi = baseHi + random.nextInt(50)     // [baseHi, baseHi+49]
if lo >= hi: lo = hi - 1
DROP = (len > lo && len < hi)
```

- So sánh hai đầu là **strict**: bằng `lo` hoặc bằng `hi` thì không drop.
- `len` ở đây là kích thước UDP datagram payload nhận từ socket, không phải kích thước toàn bộ IPv4 packet.
- Mặc định cơ sở `20` và `450`; ngưỡng thay đổi ngẫu nhiên mỗi lần gọi.

### 4.3. Phạm vi packet bị FREEZE

Trong `RecvRunnable.run()`:

- Remote port được lưu trong field `dp` phải nằm trong `7000..10000`, gồm cả hai biên.
- `freeze` phải đang bật.
- `shouldFreezeDropPacket(len)` phải trả true.
- Nếu đủ điều kiện, chương trình gọi `mkPkt()` để dựng lại IPv4 + UDP frame, rồi thêm vào `_freezeBuf`.
- Queue được giữ tối đa xấp xỉ `10000` phần tử; khi đầy, vòng lặp `poll()` phần tử cũ nhất trước khi thêm packet mới.
- Packet đã đưa vào buffer không được ghi ngay vào TUN; bộ đếm `drop` tăng.

### 4.4. Hành vi xả queue và điểm bất thường

`_flushFreezeBuffer()`:

1. Kiểm tra queue không rỗng và `tunOutChannel` còn mở.
2. Tạo `ArrayList` snapshot từ `_freezeBuf`.
3. Xóa queue gốc.
4. Khởi chạy thread `FreezeFlush` (`MyVpnService$5.run`).
5. Worker ghi từng frame vào TUN qua `writeTunSafe(..., false)`.

**Bất thường logic:** action bật FREEZE (`freeze=true`) gọi `_flushFreezeBuffer()`, còn action tắt (`freeze=false`) lại `clear()` queue. Do đó theo đúng nhánh action này, các packet tích lũy trong khi FREEZE đang bật không được xả khi tắt; chúng bị xóa. Lần bật tiếp theo cũng thường không có gì để xả vì queue đã bị clear khi tắt.

Đây là kết luận về bytecode của action `.f1`, chưa kết luận UI có thể gửi một action khác hoặc đảo nghĩa trước khi gửi hay không.

### 4.5. Guard tốc độ nhận

`RecvRunnable.run()` còn có logic thời gian:

- Đếm packet theo cửa sổ xấp xỉ 1 giây.
- Trong 5 giây kể từ timestamp `unfreeze`, có nhánh drop khi bộ đếm vượt `4000`.

Đây là guard riêng, không phải điều kiện kích thước FREEZE. Tên timestamp được đặt chưa rõ nghĩa, nhưng điều kiện so sánh trong bytecode được thấy.

### 4.6. Tác động

FREEZE không tạo bản sao TCP/UDP theo cơ chế giao thức ở tầng ứng dụng; nó giữ nguyên payload UDP nhận về, bọc thành IPv4/UDP packet và trì hoãn việc ghi vào TUN. Nếu không xả đúng lúc hoặc queue bị clear, các phản hồi bị giữ sẽ mất khỏi luồng game.

---

## 5. GHOST — phân tích lõi

### 5.1. Điều khiển trạng thái

- Action: `com.kimquynh.dev.md.g1`.
- Extra `enabled` được tôn trọng nếu có; nếu không có thì toggle field `ghost`.
- Broadcast trạng thái qua `m_bcs()`.

### 5.2. Predicate

`shouldGhostDropPacket(int payloadLen)`:

```text
DROP = payloadLen >= 55 && payloadLen <= 205
```

Hai biên đều inclusive. Predicate chỉ dùng độ dài payload, không đọc cấu trúc bên trong UDP data.

### 5.3. Đường gọi và short-circuit

Trong `handleIPv4Packet()`:

- Nếu `ghost == true` và payload nằm `55..205`: cập nhật `lastGhostDropTime`, tăng `drop`, return.
- Nếu `ghost == true` nhưng payload ngoài khoảng: gọi `forwardUdpPacketDirect()` rồi return ngay.

**Điểm quan trọng:** GHOST bật không chỉ drop packet trong khoảng. Nó chiếm quyền quyết định cho toàn bộ packet lọt tới nhánh này: packet ngoài khoảng được forward ngay, không đi tiếp qua Jitter hoặc TELE. Vì vậy bật GHOST có thể làm các bộ lọc phía sau không có cơ hội xử lý.

### 5.4. `sendGhostPacket()` không phải bộ lọc GHOST

`sendGhostPacket()` là hàm gửi raw UDP payload qua DatagramChannel được bảo vệ. Trong bytecode đã truy, helper này được worker `JitterInfinity` gọi. Nó không phải hàm kiểm tra predicate `55..205` và không được action `.g1` gọi.

---

## 6. TELE — phân tích lõi

### 6.1. Điều khiển MODE và SMOOTH

Action: `com.kimquynh.dev.md.tk`.

```text
MODE   = getIntExtra("MODE", 1)
SMOOTH = getBooleanExtra("SMOOTH", true)
_doTele(MODE, SMOOTH)
```

Constructor service đặt `teleMode = 9`, nhưng action `.tk` không truyền `MODE` sẽ dùng default `1`. Vì vậy phải phân biệt giá trị khởi tạo object với giá trị khi action khởi chạy.

`_doTele(mode,smooth)`:

- Nếu `a4` đã true: gọi `_disableTele()` và return. Lệnh thứ hai không cập nhật MODE mới; nó tắt TELE.
- Khi bắt đầu: đặt `_teleInfinityActive=false`, clear `_teleBuf`, clear `_burstPackets`, ghi `_teleStartTime`, lưu `teleMode` và `teleSmoothInfinity`, đặt `teleFinished=false`, `a4=true`, `teleActiveMode=true`, rồi broadcast `SYNC` với `_to`, `_tm`, `_r`, `ghost`, `freeze`.

### 6.2. Bộ phân loại packet — `isMovementPacket()`

Pseudo-code tương ứng bytecode:

```text
isMovementPacket(data, offset, len):
    idx = offset + 4
    if idx >= offset + len:
        return false
    value = data[idx] & 0xFF
    return value <= 15
```

Đây là heuristic dựa trên **một byte** tại vị trí `offset+4`. Không thấy parser đọc trường tọa độ, entity ID, opcode game hoặc schema Free Fire ở hàm này.

Hệ quả của điều kiện:

- `true`: byte `0..15`.
- `false`: byte `16..255`.
- Nếu dữ liệu không đủ 5 byte tính từ offset, trả `false`.

Không đủ căn cứ để gọi đây là bộ nhận diện “movement packet” chính xác của giao thức game; tên hàm là nhãn do tác giả đặt, không phải bằng chứng ngữ nghĩa.

### 6.3. Điều kiện phạm vi TELE ở chiều gửi

Trước khi vào các nhánh mode, packet đi qua một số cổng bypass trong `handleIPv4Packet()`:

- Nếu source IP hoặc destination IP thuộc `103.148.202.0/24`: UDP đi nhánh direct riêng, bỏ qua modes.
- UDP destination port trong `7000..10005`, hoặc `53`, `80`, `443`: có nhánh forward trực tiếp.
- Payload dài `1..45` byte: forward trực tiếp.

Do đó, với đường UDP thông thường được phân tích, chuỗi GHOST/Jitter/TELE chủ yếu nhận payload lớn hơn `45` byte và không thuộc các cổng bypass kể trên. Vì vậy điều kiện nội bộ TELE `payloadLen > 20` không phải điều kiện giới hạn có tác dụng rộng nhất; cổng vào trước đó đã loại phần lớn packet ngắn hơn.

### 6.4. Điều kiện enqueue `_teleBuf`

Trong TELE branch, enqueue chỉ xảy ra khi:

1. `a4 == true`.
2. UDP destination port khác `17`.
3. Payload length `> 20` (trong đường thông thường thực tế thường đã `>45` do bypass trước đó).
4. `isMovementPacket(data, payloadOffset, payloadLen) == false`, tức byte tại `offset+4` **>15**.
5. Destination port thuộc một trong hai dải `10000..10030` hoặc `20000..20030`.
6. Payload length tối thiểu `25` (bị điều kiện >45 phía trước lấn át trong đường này).

Nếu queue có ít nhất `5000` phần tử, code `poll()` phần tử cũ nhất trước khi thêm `_TP` mới.

`_TP` lưu:

- `data`: UDP payload byte array đã copy.
- `dip`: destination IP.
- `dp`: destination port.
- `sp`: source port.
- `ts`: timestamp tạo object.

### 6.5. MODE switch: điều kiện drop rộng hơn điều kiện enqueue

Sau nhánh enqueue, code xét `teleMode`. Đây là điểm phân biệt quan trọng:

- **Enqueue** chỉ giới hạn ở hai dải destination port nêu trên.
- **MODE drop** được xét trên phạm vi UDP đã vào TELE branch, không chỉ riêng hai dải cổng enqueue.

| MODE | Logic trong bytecode | Hiệu ứng |
|---:|---|---|
| `1` | Nếu payload `>20`, vào nhánh drop | Drop |
| `9` | Cùng nhánh với MODE 1 | Drop |
| `2` | `Random.nextInt(100) < 70` | Drop xấp xỉ 70%, còn lại forward |
| `4` | Nhánh drop trực tiếp | Drop |
| Khác | Không bị MODE switch drop | Có thể forward nếu không bị `_teleInfinityActive` chặn |

Các nhánh trên nằm sau điều kiện `a4`, `destPort != 17` và `payloadLen >20`. Ở luồng thông thường, payload đã qua cổng đầu `>45`.

Nếu `_teleInfinityActive == true`, nhánh sau còn có thể drop UDP destination port khác `17` với payload `>20`. Trạng thái này được dùng trong giai đoạn worker TeleInfinity đang gửi lại queue.

### 6.6. Chiều nhận — TELE cũng drop packet về

Trong `RecvRunnable.run()`:

- Khi `a4 == true`, gọi `isMovementPacket()` trên payload nhận được.
- Nếu kết quả `true` (byte tại `offset+4` ≤15), tăng `drop` và bỏ packet, không ghi vào TUN.
- Nếu kết quả `false` (byte >15), tiếp tục nhánh xử lý nhận; packet có thể tiếp tục tới FREEZE nếu các điều kiện FREEZE phù hợp.

Như vậy TELE là hai chiều:

- Outbound: có thể enqueue nhóm byte >15 và sau đó drop/forward tùy MODE.
- Inbound: drop nhóm byte ≤15 theo cùng heuristic.

### 6.7. Tắt TELE và phát lại — `_disableTele()` / `_startTeleInfinity()`

`_disableTele()`:

- `a4=false`.
- `teleFinished=true`.
- reset `posBlockCounter`, `teleActiveMode`, `forceBlockOriginalPos`, `postTelePatchActive`.
- gọi `_startTeleInfinity(true)`.

`_startTeleInfinity(boolean)` không đọc tham số boolean trong thân hàm được disassemble:

- Nếu `_teleBuf` rỗng: đặt `_teleInfinityActive=false`, broadcast Tele off, return.
- Nếu có phần tử: snapshot queue thành `ArrayList`, clear queue gốc, đặt `_teleInfinityActive=true`, chạy thread `TeleInfinity`.

Worker `MyVpnService$7.run()`:

1. Lặp qua snapshot khi `_teleInfinityActive` còn true.
2. Re-check `isMovementPacket(data,0,data.length)`.
3. Nếu true (byte ≤15), bỏ qua item.
4. Nếu false (byte >15), gọi `_send()` → `_sendRaw()`.
5. Sau lần gửi, sleep `10 ms`.
6. Cleanup: tắt `_teleInfinityActive`, clear `_teleBuf`, reset `teleActiveMode`, gọi `disableForceBlock()`, broadcast off.

`_sendRaw()` lấy hoặc tạo socket session đã `protect()` rồi gửi raw UDP payload tới `dip:dp`. Đây là phát lại payload, không tái tạo thời điểm truyền ban đầu.

### 6.8. Timestamp và SMOOTH

- `_TP.ts` được ghi lúc tạo packet.
- Worker TeleInfinity không đọc `ts`; khoảng cách gửi là `sleep(10 ms)` cố định giữa các item được gửi.
- `teleSmoothInfinity` nhận giá trị từ extra `SMOOTH`, nhưng trong các method của `MyVpnService` đã disassemble không thấy lệnh đọc field này, chỉ thấy khởi tạo/ghi. Chưa có bằng chứng `SMOOTH` thay đổi lịch gửi thực tế trong đường xử lý lõi.
- Tham số boolean của `_startTeleInfinity(boolean)` cũng không được đọc trong thân hàm.

### 6.9. Những field có tên “tọa độ/patch”

`hasTeleDest`, `forceBlockOriginalPos`, `postTelePatchActive`, `posBlockCounter`, `teleActiveMode` được khởi tạo hoặc reset trong lớp service. Action `.tp` và `.ap` có nhánh đặt `hasTeleDest=true`. Tuy nhiên trong các method của `MyVpnService` đã rà soát, không thấy `hasTeleDest`, `forceBlockOriginalPos` hoặc `postTelePatchActive` được đọc để điều khiển packet path. Vì vậy không đủ bằng chứng từ class này để khẳng định các cờ đó thực thi chức năng teleport tọa độ trong game.

---

## 7. Tương tác giữa ba chế độ và Jitter

### 7.1. Thứ tự ưu tiên

Trong nhánh UDP thông thường, thứ tự quyết định là:

1. Các bypass IP/port/length.
2. GHOST.
3. Jitter/JitterInfinity.
4. TELE.
5. Forward UDP.

Do GHOST short-circuit:

- GHOST bật + payload 55..205: drop.
- GHOST bật + payload ngoài khoảng: forward ngay, Jitter/TELE không được gọi.

Vì vậy bật GHOST có thể che khuất kết quả thử nghiệm TELE/Jitter.

### 7.2. JitterInfinity dùng chung `_teleBuf`

Action: `com.kimquynh.dev.md.jt`.

- Jitter mode và jitterInfinity có các trạng thái riêng.
- Nhánh xử lý outbound xét destination port khác `17`, payload `55..160`.
- Khi `jitterMode && jitterInfinity` cùng true và queue dưới `5000`, copy `_TP` vào `_teleBuf`, tăng `drop`, return.
- Khi `jitterInfinity` đang true nhưng không ở nhánh enqueue, có nhánh tăng drop và return.
- `_startJitterInfinity()` snapshot và clear `_teleBuf`, khởi động worker `$6.run()`.
- Worker `$6` re-check `isMovementPacket`; nếu false (byte >15) thì gọi `sendGhostPacket()` và sleep `8 ms`.

**Rủi ro tương tác:** TELE và Jitter cùng đọc/ghi một queue nhưng dùng worker, cờ hoạt động và chu kỳ gửi khác nhau. Một hành động Jitter có thể clear queue khi TELE đang có dữ liệu; hành động Jitter cũng có nhánh gọi `_disableTele()` nếu `a4` đang true. Đây là xung đột trạng thái có thật ở code path, không phải suy luận từ tên hiển thị.

### 7.3. `sendGhostPacket()` là sender dùng chung

Hàm này thực hiện gửi UDP payload qua socket session, được Jitter worker dùng. Không đồng nhất nó với `shouldGhostDropPacket()` hoặc action GHOST.

---

## 8. Các điểm sai lệch / rủi ro logic đã xác minh

| ID | Phát hiện | Bằng chứng / tác động |
|---|---|---|
| C-01 | Điều kiện `isMovementPacket` là `byte <=15` mới trả true | Nhánh `if-gt value,15` đi tới return false; nhánh còn lại trả true. Cần sửa mọi diễn giải ngược chiều trước đó. |
| C-02 | GHOST bật sẽ forward packet không khớp ngưỡng và return | Có thể bỏ qua toàn bộ Jitter/TELE phía sau. |
| C-03 | FREEZE xả queue khi bật và clear queue khi tắt | Theo action `.f1`, packet tích lũy trong lúc bật không được xả khi chuyển tắt. |
| C-04 | TELE enqueue có giới hạn cổng, MODE drop thì rộng hơn | Không được đồng nhất “packet được buffer” với “packet bị MODE drop”. |
| C-05 | TELE worker không dùng timestamp | Replay không giữ nhịp thời gian ban đầu; dùng 10 ms cố định giữa packet được gửi. |
| C-06 | `SMOOTH` được ghi nhưng chưa thấy đọc trong core service | Không có bằng chứng nó làm mượt lịch gửi ở luồng lõi. |
| C-07 | `_teleBuf` dùng chung TELE/Jitter | Có thể clear, drain hoặc gửi bằng worker khác khi chuyển trạng thái. |
| C-08 | `forwardUdpPacketDirect(..., boolean)` không đọc tham số boolean cuối | Các call site truyền true/false nhưng giá trị đó không thay đổi hành vi trong thân hàm đã disassemble. |
| C-09 | `filterCleanByte()` chỉ trả mảng đầu vào nếu length khác 0 | Không phải bộ lọc nội dung thực sự. |
| C-10 | `isBlockedIp()` luôn false | Nhánh kiểm tra blocked IP hiện không chặn địa chỉ nào qua hàm này. |
| C-11 | `mkPkt()` dựng lại cả IPv4 và UDP checksum | Packet phản hồi nhận từ socket được bọc lại thành frame đưa vào TUN; không chỉ copy payload mù. |

---

## 9. Danh mục hàm liên quan — `MyVpnService`

**Offset là `code_off` trong DEX, không phải số dòng mã nguồn.** Signature rút gọn để tiện tra cứu.

### Điều khiển service và VPN

| Hàm | Signature rút gọn | DEX code offset | Vai trò |
|---|---|---:|---|
| `run` | `()V` | `0x87cc6c` | Tạo VPN Builder, TUN và khởi động loop |
| `loop` | `()V` | `0x87c4a0` | Đọc packet từ TUN |
| `onStartCommand` | `(Intent,int,int)I` | `0x87c8a0` | Dispatcher cho action `.f1`, `.g1`, `.tk`, `.jt`, `.tp`, `.ap` |
| `doStop` | `()V` | `0x87b654` | Dọn session/socket/service state |
| `applyRuntimeOptimizations` | `()V` | `0x87ab64` | Ghi cache buffer/burst fields |
| `m_bcs` | `()V` | `0x87c578` | Broadcast trạng thái `SYNC` |

### Parser và bộ lọc

| Hàm | Signature rút gọn | DEX code offset | Vai trò |
|---|---|---:|---|
| `handleIPv4Packet` | `([B,int,FileChannel)V` | `0x87bb60` | Parser IPv4/UDP và thứ tự bộ lọc |
| `ri` | `([B,int)I` | `0x87a680` | Đọc unsigned 32-bit big-endian |
| `rs` | `([B,int)I` | `0x87a6d0` | Đọc unsigned 16-bit big-endian |
| `ip` | `(int,int,int,int)I` | `0x87a5d8` | Ghép 4 octet thành IPv4 integer |
| `isWhitelistedIp` | `(int)Z` | `0x87a630` | Kiểm tra subnet `103.148.202.0/24` |
| `isBlockedIp` | `(int)Z` | `0x87c48c` | Hiện trả false cố định |
| `isMovementPacket` | `([B,int,int)Z` | `0x87a5fc` | Heuristic byte tại offset+4, true nếu ≤15 |
| `shouldFreezeDropPacket` | `(int)Z` | `0x87ce80` | Ngưỡng FREEZE đọc `cfg` |
| `shouldGhostDropPacket` | `(int)Z` | `0x87cef8` | Drop payload 55..205 |
| `filterCleanByte` | `([B,int)[B` | `0x87a5a4` | Pass-through khi length khác 0 |
| `initAntiBanIps` | `()V` | `0x87a5bc` | Clear blocked IP map |

### FREEZE / TELE / Jitter

| Hàm | Signature rút gọn | DEX code offset | Vai trò |
|---|---|---:|---|
| `_flushFreezeBuffer` | `()V` | `0x87aa1c` | Snapshot queue và khởi chạy FreezeFlush |
| `_doTele` | `(int,boolean)V` | `0x87a954` | Bật/toggle TELE, lưu MODE/SMOOTH |
| `_disableTele` | `()V` | `0x87a91c` | Tắt TELE và gọi replay worker |
| `_startTeleInfinity` | `(boolean)V` | `0x87aaf8` | Snapshot `_teleBuf`, khởi chạy TeleInfinity |
| `_startJitterInfinity` | `()V` | `0x87aa98` | Snapshot queue, khởi chạy JitterInfinity |
| `disableForceBlock` | `()V` | `0x87b638` | Reset `forceBlockOriginalPos` và `teleFinished` |
| `broadcastPos` | `(float,float,float)V` | `0x87ab90` | Broadcast pos_x/pos_y/pos_z |
| `broadcastPosThrottled` | `()V` | `0x87abe4` | Giới hạn phát broadcast vị trí (khoảng 33 ms) |

### Socket, packet assembly và checksum

| Hàm | Signature rút gọn | DEX code offset | Vai trò |
|---|---|---:|---|
| `forwardUdpPacketDirect` | `([B,6*int,FileChannel,boolean)V` | `0x87b8bc` | Cắt payload và gửi UDP ra socket đã bảo vệ |
| `getSE` | `(long,int,int,int,FileChannel)SE` | `0x87b9c0` | Tạo/tái sử dụng UDP session và RecvRunnable |
| `mkPkt` | `([B,5*int)[B` | `0x87c674` | Tạo IPv4/UDP frame từ payload nhận về |
| `writeTunSafe` | `(FileChannel,[B,boolean)V` | `0x87cf48` | Ghi packet vào TUN; boolean có thể kích hoạt sleep random 1–2 ms |
| `sendGhostPacket` | `([B,int,int,int)V` | `0x87a6fc` | Sender raw UDP được Jitter worker dùng |
| `randomTTL` | `()B` | `0x87a658` | Random TTL 50..90 cho packet TCP tự tạo |
| `buildTcpPacket` | `(TcpSession,[B,byte,long,long)[B` | `0x87add8` | Dựng TCP packet (không phải bộ lọc 3 mode) |
| `buildIcmpReply` | `([B,int,int,int)[B` | `0x87ac18` | Dựng ICMP reply |
| `checksumRfc791` | `([B,int,int)short` | `0x87b374` | IPv4 checksum |
| `computeTcpChecksumRfc793` | `([B,int,int,int,int)short` | `0x87b508` | TCP checksum |
| `computeUdpChecksumRfc768` | `([B,int,int,int,int)short` | `0x87b59c` | UDP checksum |

---

## 10. Hàm trong lớp lồng

| Lớp / hàm | DEX code offset | Vai trò |
|---|---:|---|
| `MyVpnService$5.run()` | `0x8796bc` | FreezeFlush: ghi snapshot packet vào TUN |
| `MyVpnService$6.run()` | `0x879738` | JitterInfinity: lọc heuristic rồi gửi, sleep 8 ms |
| `MyVpnService$7._send()` | `0x879834` | Đưa `_TP` vào `_sendRaw()` |
| `MyVpnService$7._sendRaw()` | `0x879860` | Tìm/tạo socket, gửi raw UDP payload |
| `MyVpnService$7.cleanup()` | `0x87995c` | Dọn TeleInfinity và broadcast tắt |
| `MyVpnService$7.run()` | `0x879990` | TeleInfinity: duyệt snapshot, gửi và sleep 10 ms |
| `MyVpnService$RecvRunnable.run()` | `0x879a6c` | Nhận UDP response, áp TELE/FREEZE rồi ghi TUN |
| `MyVpnService$SE.touch()` | `0x879f90` | Cập nhật thời điểm hoạt động session |
| `MyVpnService$_TP.<init>()` | `0x87a2d8` | Ghi payload, IP/cổng và timestamp |

---

## 11. Những điểm chưa thể khẳng định từ phân tích này

- Không có runtime trace nên chưa đo được xác suất drop quan sát thực tế, số packet bị queue, độ trễ thật hoặc tính ổn định socket.
- Không có tài liệu protocol Free Fire được đối chiếu; `isMovementPacket()` chỉ là heuristic byte đơn.
- Chưa chứng minh `hasTeleDest`, `forceBlockOriginalPos`, `postTelePatchActive` điều khiển tọa độ hay ghi patch vào tiến trình game.
- Chưa xác minh server có chấp nhận packet được gửi lại hay packet có bị replay/duplicate ở tầng ứng dụng.
- DEX không thể tự cho biết tác động thực tế đến anti-cheat, tài khoản hoặc latency trong mọi phiên chơi.
- Phân tích hiện tập trung `MyVpnService` trong `classes2.dex`; không coi đây là khôi phục toàn bộ mã nguồn APK hoặc audit mọi thư viện bên thứ ba.

## 12. Kết luận kỹ thuật

- **FREEZE:** inbound UDP size-window buffer; điểm bất thường lớn nhất là action `.f1` flush lúc bật và clear lúc tắt.
- **GHOST:** outbound UDP size-window drop; khi bật thì short-circuit mọi packet còn lại ra khỏi Jitter/TELE.
- **TELE:** outbound MODE-based packet drop, chọn lọc queue theo port + byte heuristic, inbound drop theo cùng heuristic; khi disable gửi lại snapshot bằng worker cố định 10 ms.
- **Điểm lõi chung:** tất cả phụ thuộc thứ tự nhánh trong `handleIPv4Packet()` và `RecvRunnable.run()`, không thể đánh giá riêng predicate của một mode mà bỏ qua bypass IP/port/length và các cờ trạng thái dùng chung.
