#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
AARE="$ROOT/aare"
APP="$AARE/app"
test -f "$AARE/LICENSE"
test -f "$APP/build.gradle.kts"
python3 - "$APP" <<'PY'
from pathlib import Path
import sys

app = Path(sys.argv[1])
build = app / "build.gradle.kts"
s = build.read_text()
replacements = {
    'applicationId = "net.prototux.aare"': 'applicationId = "com.carassistant.standalone"',
    'versionCode = 10600': 'versionCode = 401',
    'versionName = "1.6.0"': 'versionName = "0.4.1"',
    '(providers.gradleProperty("aare.updateCheck").orNull != "false").toString()': '"false"',
}
for old, new in replacements.items():
    if old not in s and new not in s:
        raise SystemExit(f"Expected AARE build setting not found: {old}")
    s = s.replace(old, new)
build.write_text(s)

# Force Vietnamese even when the China ROM's system language is Chinese.
app_class = app / "src/main/java/net/prototux/aare/AareApp.kt"
source = app_class.read_text()
if "override fun attachBaseContext" not in source:
    source = source.replace(
        "import android.app.Application",
        """import android.app.Application
import android.content.Context
import android.content.res.Configuration
import java.util.Locale""",
    )
    source = source.replace(
        "class AareApp : Application() {",
        """class AareApp : Application() {
    override fun attachBaseContext(base: Context) {
        val locale = Locale("vi")
        Locale.setDefault(locale)
        val configuration = Configuration(base.resources.configuration)
        configuration.setLocale(locale)
        super.attachBaseContext(base.createConfigurationContext(configuration))
    }
""",
    )
app_class.write_text(source)
if 'Locale("vi")' not in source:
    raise SystemExit("Vietnamese locale patch was not applied")

for locale in ("values", "values-vi"):
    strings = app / "src/main/res" / locale / "strings.xml"
    s = strings.read_text()
    s = s.replace('<string name="app_name">AARE</string>',
                  '<string name="app_name">CarAsistant Standalone</string>')
    if locale == "values-vi":
        s = s.replace(
            '<string name="about_text">AARE là một bản triển khai lại mã nguồn mở của phía điện thoại trong Android Auto: nó giao tiếp trực tiếp với đầu đĩa của xe bằng giao thức chiếu Android Auto, tự vẽ màn hình xe, và chạy các ứng dụng điều hướng, phương tiện và tin nhắn mà không cần Dịch vụ Google Play.</string>',
            '<string name="about_text">CarAsistant Standalone là ứng dụng chiếu giao diện ô tô độc lập, sử dụng nền tảng giao thức AAP mã nguồn mở AARE. Ứng dụng không cần cài Android Auto hoặc Google Play Services trên điện thoại. AARE được giữ nguyên ghi nhận bản quyền theo giấy phép GPL-3.0-or-later.</string>')
        s = s.replace('AARE là gì, các liên kết của dự án và những ai đã giúp xây dựng nó',
                      'Thông tin CarAsistant Standalone và nền tảng mã nguồn mở AARE')
        s = s.replace('cài đặt Âm thanh xe hơi của AARE', 'cài đặt Âm thanh xe hơi của CarAsistant')
    else:
        s = s.replace(
            '<string name="about_text">AARE is an open-source reimplementation of the phone side of Android Auto: it speaks the Android Auto projection protocol directly to the car\'s head unit, draws the car screen itself, and runs navigation, media and messaging apps without needing Google Play Services.</string>',
            '<string name="about_text">CarAsistant Standalone is an independent car-projection app built on the open-source AARE AAP platform. It does not require Android Auto or Google Play Services on the phone. AARE copyright and GPL-3.0-or-later notices are preserved.</string>')
        s = s.replace('What AARE is, the project links, and who helped build it',
                      'CarAsistant Standalone and its open-source AARE foundation')
    strings.write_text(s)

print("Prepared CarAsistant Standalone 0.4.1 with full AARE runtime and Vietnamese UI.")
PY
