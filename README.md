# Arena AI cho Android

Ứng dụng Android bọc trang web **https://arena.ai/** thành một app riêng: mở lên là thấy
đúng giao diện web, không có thanh địa chỉ, không toolbar, không dialog của app — chỉ có
nội dung web tràn viền.

## Tính năng

- **Chỉ hiển thị website.** Toàn bộ UI là WebView chứa arena.ai. Không action bar, không
  địa chỉ, không nút điều hướng của app. Các liên kết ngoài (mailto:, tel:, intent:…) được
  đẩy sang app hệ thống; liên kết web vẫn ở lại trong app.
- **Edge-to-edge có vùng an toàn.** Thanh trạng thái và thanh điều hướng trong suốt, màu nền
  trang được tô phía sau chúng. Nội dung web được đẩy vào trong vùng an toàn (status bar,
  navigation bar, tai thỏ/display cutout, bàn phím) nên **không bao giờ trượt xuống dưới
  các thanh**.
- **Khôi phục đúng chỗ đang đọc.** Lần mở sau, app mở lại đúng URL cuối cùng và cuộn về
  đúng vị trí cũ (kể cả các khung cuộn lồng nhau bên trong trang như danh sách hội thoại).
- **Nút Back đi theo lịch sử thật của trang.** Lịch sử điều hướng (back/forward) của WebView
  được lưu xuống đĩa và khôi phục khi mở lại app, nên nút Back luôn lùi về trang trước đó của
  website thay vì chỉ dừng ở một trang bị "đóng băng" từ phiên trước. Khi đã hết lịch sử, Back
  sẽ đưa về **trang chủ arena.ai**; chỉ khi đang ở trang chủ thì Back mới thoát app.
- **Giữ đăng nhập & bộ nhớ đệm.** Cookie, localStorage, IndexedDB và cache HTTP nằm trong
  profile WebView riêng của app, được giữ qua các lần khởi động lại. Cookie được `flush()`
  xuống đĩa khi app rời foreground để không mất phiên đăng nhập.
- **Màu thanh theo trang.** App đọc màu nền thực tế của trang (`getComputedStyle(body)`) và
  `theme-color` để tô nền thanh trạng thái/điều hướng, đồng thời đổi màu icon thanh
  (sáng/tối) cho dễ đọc, tự thích ứng theme sáng/tối của trang.
- **Trang offline thân thiện.** Khi mất mạng, app tự thử lại vài lần rồi hiển thị trang
  "Không có kết nối" (bằng tiếng Việt) ngay trong WebView; tự tải lại khi có mạng trở lại.
- **Tự kết nối lại như Chrome.** App theo dõi trạng thái mạng của hệ thống. Khi mạng trở lại
  (hoặc khi quay lại app sau khi mạng đã đổi lúc đang ở nền), app tự tải lại trang để website
  tự kết nối lại — thay vì để trang "chết" hoặc hiện màn hình lỗi của chính website cho tới khi
  bạn tự refresh.
- **Link ngoài mở bằng Chrome.** Mọi liên kết trỏ ra ngoài arena.ai được đẩy sang Chrome (hoặc
  trình duyệt mặc định) thay vì mở trong app. Riêng các trang **đăng nhập** (Google/Apple) được
  giữ lại trong WebView để phiên đăng nhập được lưu vào app — xem mục "Đăng nhập" bên dưới.
- **Theo chế độ tối/sáng của hệ thống.** Theme có `isLightTheme` theo ngày/đêm nên WebView báo
  đúng `prefers-color-scheme`; arena.ai tự chuyển giao diện sáng/tối, kéo theo màu thanh trạng
  thái/điều hướng, đúng theo cài đặt hệ thống.
- **Giữ đăng nhập khi treo nền lâu.** Chấp nhận cookie bên thứ ba, flush cookie khi ẩn UI
  (`onTrimMemory`), và sao lưu `sessionStorage` sang `localStorage` để phiên không mất khi hệ
  thống thu hồi tiến trình WebView lúc app ở nền lâu.

## Yêu cầu để build

- **JDK 17+** (đã test với JDK 25).
- **Android SDK** với `compileSdk 36` và build-tools tương ứng
  (`ANDROID_HOME` hoặc `local.properties` trỏ tới SDK).
- Kết nối mạng lần đầu để Gradle tải dependency và Gradle distribution.

## Build

Dùng Gradle wrapper có sẵn:

```bash
./gradlew :app:assembleDebug
```

APK debug tạo ra tại:

```
app/build/outputs/apk/debug/app-debug.apk
```

Cài thử lên máy/emulator đang kết nối:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> APK debug có `applicationId` là `ai.arena.app.debug` (thêm hậu tố `.debug`) để cài song
> song với bản release. Bản release dùng `ai.arena.app`.

### Bản release (có ký)

Thông tin ký nằm trong file `.env` ở thư mục gốc dự án (`.env` đã được `.gitignore`,
**không commit**):

```dotenv
APP_ID=ai.arena.app
APP_VERSION_CODE=1
APP_VERSION_NAME=1.0.0

KEYSTORE_FILE=release.jks          # tương đối so với gốc dự án, hoặc đường dẫn tuyệt đối
KEYSTORE_PASSWORD=REDACTED
KEY_ALIAS=arena
KEY_PASSWORD=REDACTED
```

Rồi build:

```bash
./gradlew :app:assembleRelease
```

APK đã ký nằm tại `app/build/outputs/apk/release/app-release.apk`. Kiểm tra chữ ký:

```bash
$ANDROID_HOME/build-tools/37.0.0/apksigner verify --print-certs \
    app/build/outputs/apk/release/app-release.apk
```

> **Giữ `release.jks` và mật khẩu cẩn thận.** Mất keystore hoặc mật khẩu thì không thể
> phát hành bản cập nhật cho những máy đã cài app (Android từ chối cập nhật khác chữ ký).
> Keystore hiện tại: RSA 4096-bit, PKCS12, hạn 10000 ngày, `CN=Arena AI, O=Arena, C=VN`.

Nếu không có `.env`, release build ra APK **chưa ký** — dùng bản debug để chạy thử.

## Tùy chỉnh

Mở `app/src/main/java/ai/arena/app/MainActivity.kt`:

- **Đổi URL gốc:** hằng `BASE_URL` trong `companion object` (mặc định `https://arena.ai/`).
  Nhớ cập nhật cả `SITE_ORIGINS` và bộ lọc host (`isSiteHost`, `Bridge.isSiteUrl`,
  `AndroidManifest.xml`) nếu đổi sang tên miền khác.
- **Bật/tắt giả lập User-Agent Chrome:** hằng `NORMALIZE_USER_AGENT`. Mặc định `true` để bỏ
  dấu hiệu WebView (`; wv`, `Version/4.0`) — nhiều site chặn đăng nhập khi thấy user-agent
  của WebView. Đặt `false` để gửi nguyên user-agent gốc.
- **Danh sách host đăng nhập giữ trong app:** sửa `AUTH_HOSTS` trong `MainActivity.kt`.
  Mọi host khác (không thuộc arena.ai) sẽ mở bằng Chrome.
- **Tắt sao lưu sessionStorage:** đặt `PERSIST_SESSION_STORAGE = false` trong
  `InjectedScripts.kt` (mặc định bật, giúp không bị đăng xuất khi app ở nền lâu).
- **Sao lưu dữ liệu phiên:** xem `app/src/main/res/xml/backup_rules.xml` (Android ≤ 11) và
  `data_extraction_rules.xml` (Android 12+). Đã cấu hình sẵn để giữ cookie/localStorage/
  IndexedDB và SharedPreferences khi cài lại hoặc chuyển máy.

## Kiến trúc

| File | Vai trò |
|------|---------|
| `MainActivity.kt` | Cửa sổ edge-to-edge, xử lý insets, tạo WebView, clients (download, file chooser, quyền camera/mic), logic khôi phục phiên. |
| `InjectedScripts.kt` | JavaScript chèn vào mọi trang từ lúc document-start: theo dõi cuộn/URL/theme và thuật toán khôi phục vị trí cuộn. |
| `Bridge.kt` | Đầu nhận phía host của giao thức nhỏ giữa JS và app (kiểm tra hợp lệ, chỉ chấp nhận origin arena.ai). |
| `SessionStore.kt` | Lưu URL cuối cùng và vị trí cuộn theo từng URL (SharedPreferences, ghi có debounce). |
| `CssColor.kt` | Bộ phân tích màu CSS (hex/rgb/rgba/hsl…) để tô màu thanh. |
| `OfflinePage.kt` | Trang HTML "Không có kết nối" hiển thị trong WebView. |

**Vì sao dùng container có padding cho insets?** App dùng `WindowCompat.setDecorFitsSystemWindows(window, false)`
trên API ≥ 30 và tự đệm padding cho container chứa WebView dựa trên `WindowInsetsCompat`
(system bars + display cutout + IME). Cách này chắc chắn hơn là đệm (padding) trực tiếp lên
WebView. Trên API 24–29, app dùng chế độ "fit system windows" cổ điển (insets bàn phím
không đáng tin cậy khi edge-to-edge trên các bản Android cũ), vốn cũng đã tạo vùng an toàn.

**Khôi phục vị trí cuộn** hoạt động bằng cách: mỗi lần cuộn, JS gửi lên `window.scrollY` cùng
tối đa 2 vùng cuộn lồng nhau (nhận diện bằng selector CSS + tỉ lệ). Khi mở lại, host gọi
`window.__arena.restore(...)`; hàm này thử lại trong ~4 giây cho tới khi nội dung (thường
render bất đồng bộ) đủ dài để cuộn tới đúng chỗ. Việc khôi phục sẽ dừng ngay khi người dùng
chạm/cuộn.

## Hạn chế đã biết

- **Cloudflare:** arena.ai được bảo vệ bởi Cloudflare. Trên thiết bị thật, thử thách
  Cloudflare có thể xuất hiện và thường tự giải sau khi qua JavaScript challenge. App không
  can thiệp gì vào trang nên hành vi giống hệt trình duyệt.
- **Đăng nhập Google/OAuth:** để giữ phiên đăng nhập trong app, các trang đăng nhập Google/Apple
  (`accounts.google.com`, `consent.google.com`, `myaccount.google.com`, `appleid.apple.com`…)
  được **giữ trong WebView** thay vì đẩy sang Chrome — vì phiên tạo trong Chrome sẽ **không**
  dùng chung với app. Tuy nhiên Google đôi khi vẫn chặn đăng nhập trong "embedded browser"
  (báo "This browser or app may not be secure"). Nếu gặp, hãy đăng nhập bằng email/mật khẩu nếu
  site hỗ trợ. App đã chuẩn hoá User-Agent giống Chrome để giảm bị chặn.
  (Danh sách host đăng nhập nằm ở `AUTH_HOSTS` trong `MainActivity.kt`.)
- Ứng dụng chưa được chạy thử trên thiết bị/emulator trong môi trường build hiện tại (không
  có system image); phần build và cấu hình manifest đã được kiểm tra tự động.

## Giấy phép

Dự án chỉ đóng gói website công khai arena.ai để dùng cá nhân. Icon lấy từ
`apple-touch-icon` của arena.ai; mọi nhãn hiệu thuộc về chủ sở hữu tương ứng.
