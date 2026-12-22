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


# CarAsistant does not download or auto-update extracted Google phone private keys.
main_activity = app / "src/main/java/net/prototux/aare/ui/MainActivity.kt"
ui = main_activity.read_text()
ui = ui.replace(
    '.clickable { ctx.startService(Intent(ctx, ProjectionService::class.java).setAction(ProjectionService.ACTION_DOWNLOAD_CERT)) }',
    ''
)
start = ui.find('            TextButton(enabled = !downloading, onClick = {')
end_marker = '            }) { Text(stringResource(if (downloading) R.string.cert_action_downloading else R.string.cert_action_download)) }'
if start < 0 or end_marker not in ui[start:]:
    raise SystemExit("Could not locate AARE certificate-download button; refusing an unsafe partial patch")
end = ui.index(end_marker, start) + len(end_marker)
ui = ui[:start] + '            Text("CarAsistant khong tai hoac trich xuat khoa rieng Google/OEM.")' + ui[end:]
toggle = '''        Toggle(stringResource(R.string.cert_auto_update_title), stringResource(R.string.cert_auto_update_subtitle), autoUpdate) {
            autoUpdate = it; settings.certAutoUpdate = it; CertificateUpdates.refresh(ctx)
        }'''
if toggle not in ui:
    raise SystemExit("Could not locate AARE automatic certificate-update toggle")
ui = ui.replace(toggle, '        Text("Tu dong cap nhat chung chi Google da tat trong ban CarAsistant.")')
ui = ui.replace(
    '/** The Google-issued certificate expires soon or has expired (see CertificateUpdates): tap to download a newer one. */',
    '/** Certificate-expiry notice only. CarAsistant does not download third-party phone private keys. */'
)
main_activity.write_text(ui)

projection_service = app / "src/main/java/net/prototux/aare/service/ProjectionService.kt"
service = projection_service.read_text()
download_action = '''        if (retry) {
            val download = PendingIntent.getService(this, CERT_DOWNLOAD_NOTIFICATION_ID,
                Intent(this, ProjectionService::class.java).setAction(ACTION_DOWNLOAD_CERT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            builder.addAction(Notification.Action.Builder(null, getString(R.string.notif_action_download_cert), download).build())
        }
'''
if download_action not in service:
    raise SystemExit("Could not locate AARE notification certificate-download action")
service = service.replace(download_action, '')
projection_service.write_text(service)

app_class = app / "src/main/java/net/prototux/aare/AareApp.kt"
source = app_class.read_text()
if "Settings(this).certAutoUpdate = false" not in source:
    source = source.replace(
        "Settings(this).settleDefaults()",
        "Settings(this).settleDefaults()\n        Settings(this).certAutoUpdate = false"
    )
app_class.write_text(source)

print("Prepared CarAsistant Standalone 0.4.1 with full AARE runtime and Vietnamese UI.")
PY
