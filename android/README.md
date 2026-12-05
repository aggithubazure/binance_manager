# Binance Manager – Android (độc lập)

Ứng dụng Android native (Kotlin + Jetpack Compose, Material 3, giao diện tiếng Việt, dark vàng/đen) để quản lý và giao dịch **Binance Futures USDⓈ-M**.

**Không cần server.** Ứng dụng gọi trực tiếp REST `https://fapi.binance.com` (Testnet: `https://testnet.binancefuture.com`), ký HMAC-SHA256 ngay trên điện thoại và kết nối trực tiếp WebSocket Binance (`!markPrice@arr@1s`, user data stream với listenKey + keepalive 30 phút + tự reconnect backoff). API key/secret chỉ lưu cục bộ trên máy.

## Chức năng

| Tab | Nội dung |
| --- | --- |
| Terminal | Chọn symbol; giá mark/funding realtime; nến (1m/5m/15m/1H/4H/1D, vuốt/zoom) với đường giá, entry, liq, TP, SL; đặt LIMIT / MARKET / STOP / STOP_MARKET / TRAILING_STOP_MARKET (reduceOnly, positionSide); khối lượng theo USDT hoặc coin; thanh % số dư; TP/SL kèm theo (MARK/CONTRACT); đòn bẩy, Cross/Isolated, One-Way/Hedge |
| Vị thế | Positions (entry, mark, liq, PnL/ROI, margin, notional) với sửa TP/SL (hủy TP/SL closePosition cũ rồi đặt mới), đóng Market 100%, đóng Limit theo %, đóng tất cả, nạp/rút margin isolated; Open Orders (amount coin và ≈ USDT) với sửa giá/khối lượng, hủy 1 lệnh, hủy tất cả. Cập nhật realtime qua user data stream |
| Dashboard | Wallet / Margin / Available / Unrealized PnL / Margin Ratio; biểu đồ PnL + PnL Calendar (từ `/fapi/v1/income`); History (orders / trades / funding) |
| Key | Thêm / đổi tên / bật-tắt / xóa key (Mainnet/Testnet), Test Connection (`/fapi/v2/account`, kiểm tra `canTrade`), chuyển tài khoản |
| Cài đặt | Khóa app bằng sinh trắc học/PIN, xác thực trước khi đặt lệnh, FLAG_SECURE ở tab Key, xác nhận lệnh, xem Audit log |

Nghiệp vụ được port từ `backend/` của repo: làm tròn tickSize/stepSize bằng `BigDecimal` (làm tròn xuống), kiểm tra minQty/minNotional, đồng bộ thời gian khi gặp `-1021`, bảng dịch lỗi Binance sang tiếng Việt, logic TP/SL.

## Cấu trúc

```
android/
  app/src/main/java/com/binancemanager/futures/
    binance/   BinanceClient (OkHttp, ký HMAC), Rules (tick/step), Errors (tiếng Việt), TimeSync
    account/   AccountRepository, lưu key mã hóa
    crypto/    SecretCipher + Android Keystore (AES-256-GCM, key không xuất được)
    domain/    FuturesService, TP/SL, PnL, models
    ws/        Market stream + user data stream, chuẩn hóa event, reconnect
    audit/     Room (audit log, không chứa secret)
    settings/  DataStore
    data/      TradingStore (state realtime), KeyManager, Authenticator (BiometricPrompt)
    di/        Koin
    ui/        Compose: terminal, positions, dashboard, keys, settings
  app/src/test/ unit test JVM (56 test)
```

## Build

Yêu cầu: JDK 17, Android SDK (platform 35, build-tools 35.0.0). Tạo `android/local.properties` (đã được git-ignore):

```
sdk.dir=C\:\\path\\to\\Android\\sdk
```

```bash
cd android
./gradlew assembleDebug     # APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew test              # unit test JVM
./gradlew lint
```

(Windows: `gradlew.bat`, cần đặt `JAVA_HOME` trỏ tới JDK 17.)

## Cài APK

1. Copy `app-debug.apk` vào điện thoại (Android 8.0+ / API 26+), hoặc `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
2. Cho phép "Cài ứng dụng từ nguồn không rõ" nếu cài thủ công.

## Thử với key Testnet

1. Vào <https://testnet.binancefuture.com>, đăng nhập và tạo API Key / Secret (Futures Testnet).
2. Trong app: tab **Key** → **+ Thêm API Key** → chọn **Testnet**, dán key và secret → **Lưu**.
3. Bấm **Test** để kiểm tra kết nối và quyền `canTrade`, sau đó **Dùng** để chọn tài khoản.
4. Qua tab **Terminal**, đặt thử lệnh nhỏ; theo dõi ở tab **Vị thế**.

## TP/SL khi đặt lệnh và khi sửa lệnh

- Trong form đặt lệnh, mục **TP/SL** nhập theo **Giá** hoặc **ROI%** (ROI tính trên margin: giá = entry × (1 ± ROI/100/đòn bẩy); entry là giá limit/stop, hoặc mark với lệnh Market). TP/SL được kiểm tra đúng phía theo Long/Short.
- Binance Futures không có lệnh kèm TP/SL. Lệnh Market khớp ngay thì TP/SL (`TAKE_PROFIT_MARKET`/`STOP_MARKET`, `closePosition=true`) được đặt ngay. Lệnh Limit/Stop chưa khớp thì TP/SL được **lưu cục bộ** và tự đặt khi lệnh khớp (qua user data stream hoặc khi đồng bộ lại). Vì vậy app cần đang mở/kết nối; nếu lệnh khớp lúc app tắt, TP/SL sẽ được đặt ở lần mở/đồng bộ tiếp theo.
- Lệnh chờ: bấm **Sửa / TP-SL** để xem, sửa, đặt hoặc xóa (để trống) TP/SL chờ khớp. Lệnh reduce-only/đóng vị thế và Trailing Stop không hỗ trợ TP/SL kèm theo.
- Vị thế đang mở: nút **TP/SL** liệt kê `openAlgoOrders`, hủy các lệnh `closePosition` cũ theo `algoId` rồi đặt mới qua `algoOrder`.
- **Algo Order API**: Binance đã chuyển toàn bộ lệnh điều kiện (`STOP`, `STOP_MARKET`, `TAKE_PROFIT`, `TAKE_PROFIT_MARKET`, `TRAILING_STOP_MARKET`) sang `POST /fapi/v1/algoOrder` (`algoType=CONDITIONAL`, `triggerPrice` thay `stopPrice`, `activatePrice`); gửi chúng tới `/fapi/v1/order` sẽ bị lỗi `-4120`. App đặt mọi lệnh điều kiện qua algo, tab Lệnh chờ gộp `openOrders` + `openAlgoOrders` (id algo = `algoId`), hủy/hủy tất cả gọi cả hai endpoint, và nhận `ALGO_UPDATE` qua user data stream.
- Binance không có API sửa lệnh algo: **Sửa** lệnh điều kiện = hủy rồi đặt lại (không nguyên tử). Nếu đặt lại thất bại, app báo rõ và cố đặt lại lệnh cũ; hãy kiểm tra lại tab Lệnh chờ.

## Thông báo khớp lệnh

Cài đặt → **Thông báo khớp lệnh**. Thông báo Android (tiếng Việt) kèm symbol, hướng, giá khớp, khối lượng ≈ USDT, PnL đã chốt (TP/SL/đóng/thanh lý) và tên tài khoản; không chứa key/secret. Bấm vào thông báo mở tab **Vị thế**.

- **Phân loại**: *Entry* (lệnh mở vị thế), *TP* (`TAKE_PROFIT[_MARKET]` khớp), *SL* (`STOP`/`STOP_MARKET`/`TRAILING_STOP_MARKET` khớp), *Khác* (đóng vị thế, thanh lý, ADL, margin call, lệnh bị hủy/hết hạn/từ chối). Khớp một phần được ghi rõ "(một phần)" và cập nhật tại chỗ khi khớp tiếp. Việc hủy/hết hạn các lệnh TP/SL do app thay thế hoặc do vị thế đã đóng bị bỏ qua để tránh nhiễu.
- Bật/tắt riêng từng loại; mỗi loại có kênh thông báo với âm báo + kiểu rung riêng (đổi âm qua nút *Đổi âm báo từng loại*, tức cài đặt kênh của hệ thống). Có nút **Thử** từng loại.
- **Chống trùng**: khử theo `tài khoản + orderId + khối lượng đã khớp lũy kế`.
- **App đang mở**: chỉ hiện snackbar trong app + phát âm, không đẩy thông báo hệ thống (tránh trùng).
- **Thông báo khớp lệnh nền** (tùy chọn): chạy Foreground Service (loại `specialUse`) giữ user data stream (listenKey, keepalive 30 phút, tự kết nối lại có backoff) cho mọi tài khoản đang bật, kèm một thông báo thường trực nhỏ. Cần cấp quyền thông báo (Android 13+) và nên **bỏ tối ưu pin** cho app (nút trong Cài đặt); một số hãng (Xiaomi, Oppo, Samsung...) còn cần bật "Tự khởi chạy"/khóa app. Tùy chọn *Tự chạy lại sau khi khởi động máy* dùng `BOOT_COMPLETED`. Khi dịch vụ chạy, TP/SL chờ khớp cũng được đặt ngay khi entry khớp dù app đóng.
- Giới hạn: các lần khớp xảy ra lúc mất kết nối không được phát lại thành thông báo (chỉ đồng bộ lại TP/SL chờ); Android/hãng máy vẫn có thể dừng dịch vụ.

## Biểu đồ nến (tab Terminal)

- **Realtime**: nến cuối và giá cập nhật qua WebSocket kline (`<symbol>@kline_<interval>`, Binance đẩy ~250 ms–1 giây/lần); sang chu kỳ mới tự thêm nến. Nếu WS im lặng >3 giây, app tự **poll REST** `klines` mỗi 2 giây (nến cuối + 4 nến trước) cho tới khi WS có dữ liệu lại. Đổi symbol/khung nạp lại 500 nến; nút Làm mới nạp lại toàn bộ. Socket chỉ mở khi màn hình hiển thị.
- **Đường phủ**: Mark, Entry, Liq, lệnh mở của symbol đang xem (Limit/Stop, gồm cả lệnh algo), TP/SL (lệnh `closePosition`/`reduceOnly`), Trailing, và TP/SL chờ khớp. Đường được dựng lại từ danh sách lệnh/vị thế realtime nên đổi sau khi sửa/hủy/đặt lệnh.
- **Cảm ứng**: nhấn giữ hoặc chạm để hiện crosshair kèm O/H/L/C, % thay đổi, khối lượng và thời gian nến; sau khi nhấn giữ có thể kéo để di chuyển; chạm lại cùng nến để ẩn. Kéo ngang để xem nến cũ (tự tải thêm lịch sử), pinch để zoom; kéo dọc vẫn cuộn màn hình.
- **WebSocket Binance Futures**: các URL cũ `wss://fstream.binance.com/ws|stream` đã bị Binance ngừng (23/04/2026). App dùng URL định tuyến mới: `wss://fstream.binance.com/market/ws/...` (mark price, kline), `wss://fstream.binance.com/private/ws?listenKey=...&events=...` (user data). Testnet vẫn dùng `wss://stream.binancefuture.com/ws/...` (chưa kiểm chứng).

## Chọn cặp giao dịch

- Tab **Vị thế** / **Lệnh mở**: chạm vào tên cặp (gạch chân, có mũi tên) để chuyển sang Terminal và xem biểu đồ cặp đó; nút Sửa/Hủy/TP-SL không bị ảnh hưởng.
- Bộ chọn cặp ở Terminal: để trống ô tìm kiếm thì hiện tối đa 6 cặp xem gần đây (lưu bền trong DataStore, mới nhất lên đầu, không trùng; chọn từ tab Vị thế cũng tính; thiếu thì bổ sung BTC/ETH/BNB/SOL/XRP/DOGE USDT); gõ để tìm thì hiện tối đa 6 kết quả (khớp chính xác → đầu chuỗi → chứa chuỗi; chỉ USDT-M perpetual đang TRADING).

## Đóng vị thế tùy chỉnh và ước tính lời/lỗ TP/SL

- **Đóng vị thế** (Market hoặc Limit, luôn reduce-only): ngoài 25/50/75% có ô nhập khối lượng tùy chỉnh theo **coin hoặc USDT** (nút chuyển đơn vị tự quy đổi, đơn vị được nhớ cho lần sau); **Max** = đóng toàn bộ. USDT quy đổi theo mark (Market) hoặc giá Limit đã nhập; khối lượng làm tròn xuống theo stepSize, kiểm tra minQty/minNotional (đóng toàn bộ vị thế thì được miễn) và không được vượt size vị thế. Hộp thoại hiện ≈ USDT, % vị thế và PnL ước tính của phần đóng.
- **Ước tính lời/lỗ TP/SL** hiện ngay khi nhập ở form đặt lệnh, hộp thoại Sửa/TP-SL của lệnh mở và hộp thoại TP/SL của vị thế: PnL = (giá TP/SL − giá vào) × khối lượng × (Long +1 / Short −1), kèm % ROI theo đòn bẩy; xanh khi lời, đỏ khi lỗ, cảnh báo khi TP/SL sai phía. Giá vào là entry của vị thế, hoặc giá Limit/Stop (Market: mark) khi lệnh chưa khớp. Ở form đặt lệnh chưa biết Mua hay Bán nên app suy ra hướng từ vị trí TP/SL (hoặc hiện cả Long/Short khi nhập theo ROI%). Ước tính **chưa gồm phí** (taker ~0,05%/chiều).

## Bảo mật

- API key/secret được mã hóa bằng Android Keystore (AES-256-GCM, key không xuất được khỏi phần cứng/TEE nếu thiết bị hỗ trợ), chỉ lưu trên máy. Secret không bao giờ được log, không hiển thị lại; UI chỉ hiện key đã che (`vmPU...8k9L`).
- `allowBackup=false` và data-extraction rules loại trừ toàn bộ dữ liệu app khỏi backup/chuyển máy; chỉ cho phép HTTPS (network security config, không cleartext).
- Tùy chọn: khóa app bằng sinh trắc học/PIN thiết bị, xác thực trước khi đặt lệnh, chặn chụp màn hình ở tab Key.
- **Khi tạo API key trên Binance: chỉ bật quyền Enable Futures, TẮT Enable Withdrawals, và giới hạn IP nếu có thể.**
- Không commit key thật vào repo. Điện thoại bị root/malware vẫn có thể là rủi ro; hãy dùng khóa màn hình.
- Giao dịch futures có đòn bẩy, rủi ro cao. Hãy thử Testnet trước khi dùng Mainnet.

## Chẩn đoán lỗi / crash

- App ghi nhật ký lỗi vào `filesDir/crash.log` (nội bộ app, không lộ secret: chữ ký, secret, API key, listenKey và chuỗi dài đều bị che; giới hạn ~20k ký tự).
- Nếu lần chạy trước bị crash, lần mở sau app hiện hộp thoại "Báo cáo lỗi" (nút Sao chép / Đóng). Nếu lỗi xảy ra ngay lúc khởi động, app hiện màn hình "Không khởi động được ứng dụng" kèm báo cáo thay vì tự thoát.
- Lỗi ở luồng nền/coroutine được ghi lại và bỏ qua (không làm sập app).
- Database audit log dùng fallback destructive khi nâng cấp schema (chỉ mất lịch sử audit); API key lưu riêng (`accounts_secure`) nên **không bao giờ bị xóa** bởi migration.
- Key/secret chỉ được chứa ký tự ASCII in được (không khoảng trắng/ký tự ẩn); ký tự lạ khi dán sẽ bị từ chối với thông báo rõ ràng.

## Ký bản release

Tạo keystore (một lần) và file `android/keystore.properties` (đã git-ignore):

```
storeFile=release.jks
storePassword=...
keyAlias=binance-manager
keyPassword=...
```

```bash
keytool -genkeypair -v -keystore android/release.jks -alias binance-manager -keyalg RSA -keysize 2048 -validity 10000
cd android && ./gradlew assembleRelease   # app/build/outputs/apk/release/
```

Không có `keystore.properties` thì bản release không được ký.

## Chưa kiểm chứng

- Chưa chạy trên thiết bị thật / emulator có tăng tốc; chưa thử với Binance thật (Mainnet hoặc Testnet): các luồng đặt lệnh, WebSocket, Keystore và BiometricPrompt chỉ được kiểm tra bằng unit test JVM (HMAC với test vector công khai của Binance, làm tròn, TP/SL, dịch lỗi, chuẩn hóa WS, mã hóa key qua interface) và biên dịch/lint.
- Biểu đồ: URL WebSocket định tuyến mới (`/market`, `/private`) lấy từ thông báo/tài liệu Binance qua kết quả tìm kiếm (trang docs chặn truy cập tự động); chưa kết nối thật. Chưa rõ tham số `events=` ở `/private` là bắt buộc hay tùy chọn (app luôn gửi đủ 5 sự kiện), và Testnet đã chuyển URL mới chưa. Cử chỉ crosshair/pan/pinch/cuộn dọc chưa thử trên màn hình cảm ứng thật.
- Giao diện chưa được kiểm tra trực quan trên màn hình thật.
- Thông báo khớp lệnh chưa chạy trên thiết bị thật: chỉ logic phân loại/khử trùng/định dạng được unit test. Chưa kiểm chứng kênh/âm báo, quyền POST_NOTIFICATIONS, Foreground Service `specialUse`, tự chạy sau reboot, bỏ tối ưu pin, và các quy ước sự kiện Binance (thanh lý `autoclose-`, ADL `adl_autoclose`, hủy/hết hạn lệnh `closePosition`) dựa trên tài liệu.
- **Algo Order API chưa thử với Binance thật**: tham số/định dạng `POST/DELETE /fapi/v1/algoOrder`, `DELETE /fapi/v1/algoOpenOrders`, `GET /fapi/v1/openAlgoOrders`, `GET /fapi/v1/algoOrder` và sự kiện `ALGO_UPDATE` được lấy từ thư viện chính thức `binance/binance-connector-js` và tài liệu cộng đồng (trang developers.binance.com chặn truy cập tự động), được kiểm tra bằng mock. Chưa rõ Testnet đã hỗ trợ algo chưa; chưa kiểm chứng việc `ORDER_TRADE_UPDATE` của lệnh algo đã kích hoạt có giữ `ot` gốc hay không (app dùng thêm `ALGO_UPDATE` để phân loại TP/SL nên vẫn đúng ở cả hai trường hợp).
