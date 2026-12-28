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
    'versionCode = 10600': 'versionCode = 404',
    'versionName = "1.6.0"': 'versionName = "0.4.4"',
    '(providers.gradleProperty("aare.updateCheck").orNull != "false").toString()': '"false"',
}
for old, new in replacements.items():
    if old not in s and new not in s:
        raise SystemExit(f"Expected AARE build setting not found: {old}")
    s = s.replace(old, new)
# Build against the pinned SDK, but target the Redmi K50 Ultra stable Android 15 API.
s = s.replace("targetSdk = 37", "targetSdk = 35")
if "targetSdk = 37" in s:
    raise SystemExit("Could not lower target SDK for Android 15 compatibility")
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
        s = s.replace(
            '<string name="cert_expiry_banner_subtitle">Những xe chỉ chấp nhận chứng chỉ đó sẽ từ chối AARE. Nhấn để tải xuống chứng chỉ mới hơn.</string>',
            '<string name="cert_expiry_banner_subtitle">Một số đầu xe có thể từ chối phiên kết nối khi chứng chỉ đã hết hạn. CarAsistant không tải hoặc nhập khóa riêng Google/OEM.</string>')
    else:
        s = s.replace(
            '<string name="about_text">AARE is an open-source reimplementation of the phone side of Android Auto: it speaks the Android Auto projection protocol directly to the car\'s head unit, draws the car screen itself, and runs navigation, media and messaging apps without needing Google Play Services.</string>',
            '<string name="about_text">CarAsistant Standalone is an independent car-projection app built on the open-source AARE AAP platform. It does not require Android Auto or Google Play Services on the phone. AARE copyright and GPL-3.0-or-later notices are preserved.</string>')
        s = s.replace('What AARE is, the project links, and who helped build it',
                      'CarAsistant Standalone and its open-source AARE foundation')
        s = s.replace(
            '<string name="cert_expiry_banner_subtitle">Cars that only accept it will refuse AARE. Tap to download a newer one.</string>',
            '<string name="cert_expiry_banner_subtitle">Some head units may refuse the session after this certificate expires. CarAsistant does not download or import Google/OEM private keys.</string>')
    strings.write_text(s)


# CarAsistant does not download or auto-update extracted Google phone private keys.
main_activity = app / "src/main/java/net/prototux/aare/ui/MainActivity.kt"
ui = main_activity.read_text()
# Do not perform network/update work from Activity resume in the standalone launcher.
resume_block = """    override fun onResume() {
        super.onResume()
        UpdateChecker.refresh(this)
    }
"""
if resume_block not in ui:
    raise SystemExit("Could not locate Activity update hook")
ui = ui.replace(resume_block, "    // Standalone: no background update/network work on launcher resume.\\n")
ui = ui.replace(
    '.clickable { ctx.startService(Intent(ctx, ProjectionService::class.java).setAction(ProjectionService.ACTION_DOWNLOAD_CERT)) }',
    ''
)
start = ui.find('            TextButton(enabled = !downloading, onClick = {')
end_marker = '            }) { Text(stringResource(if (downloading) R.string.cert_action_downloading else R.string.cert_action_download)) }'
if start < 0 or end_marker not in ui[start:]:
    raise SystemExit("Could not locate AARE certificate-download button; refusing an unsafe partial patch")
end = ui.index(end_marker, start) + len(end_marker)
ui = ui[:start] + '            Text("CarAsistant không tải hoặc trích xuất khóa riêng Google/OEM.")' + ui[end:]
toggle = '''        Toggle(stringResource(R.string.cert_auto_update_title), stringResource(R.string.cert_auto_update_subtitle), autoUpdate) {
            autoUpdate = it; settings.certAutoUpdate = it; CertificateUpdates.refresh(ctx)
        }'''
if toggle not in ui:
    raise SystemExit("Could not locate AARE automatic certificate-update toggle")
ui = ui.replace(toggle, '        Text("Tự động cập nhật chứng chỉ Google đã tắt trong bản CarAsistant.")')
import_button = '            TextButton(onClick = { certPicker.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.cert_action_import)) }'
if import_button not in ui:
    raise SystemExit("Could not locate manual certificate/key import button")
ui = ui.replace(import_button, '')
if "certPicker.launch(arrayOf" in ui:
    raise SystemExit("A manual certificate/private-key import action remains in the phone UI")
ui = ui.replace(
    '/** The Google-issued certificate expires soon or has expired (see CertificateUpdates): tap to download a newer one. */',
    '/** Certificate-expiry notice only. CarAsistant does not download third-party phone private keys. */'
)
# The certificate-expiry banner is informational only. Never trigger the upstream
# downloader: it fetches a Google Android Auto private key from a third-party mirror.
banner_action = '.clickable { ctx.startService(Intent(ctx, ProjectionService::class.java).setAction(ProjectionService.ACTION_DOWNLOAD_CERT)) }'
if banner_action in ui or "ACTION_DOWNLOAD_CERT" in ui:
    raise SystemExit("A certificate private-key download action remains reachable from the phone UI")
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


# No-elevation build: do not probe, bind, request or invoke Shizuku/root.
# AARE remains the full projection runtime; features requiring a privileged helper
# stay unavailable and the car-audio path falls back to Android playback capture.
privileged = app / "src/main/java/net/prototux/aare/privileged/Privileged.kt"
p = privileged.read_text()
p = p.replace('import android.content.pm.PackageManager\n', '')
p = p.replace('import net.prototux.aare.root.Root\n', '')
p = p.replace('import rikka.shizuku.Shizuku\n', '')
p = p.replace('''        running = { Shizuku.pingBinder() && !Shizuku.isPreV11() },
        allows = { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED },
        rootAllowed = Root.allowed(context),
        rootFound = Root.found(),''', '''        running = { false },
        allows = { false },
        rootAllowed = false,
        rootFound = false,''')
# Remove Shizuku binder listener state and make watch a no-op refresh.
start = p.find('    // --- watching: Shizuku')
if start >= 0:
    end = p.find('    /**\n     * Keeps [state] current', start)
    if end < 0:
        raise SystemExit("Could not locate privileged watcher documentation")
    p = p[:start] + p[end:]
start = p.find('    fun watch(context: Context): AutoCloseable {')
if start < 0:
    raise SystemExit("Could not locate Privileged.watch")
end = p.rfind('\n}')
if end < start:
    raise SystemExit("Could not locate end of Privileged class")
p = p[:start] + '''    fun watch(context: Context): AutoCloseable {
        refresh(context.applicationContext)
        return AutoCloseable { }
    }
''' + p[end:]
if 'Shizuku.pingBinder()' in p or 'Root.allowed(context)' in p or 'Shizuku.addBinderReceivedListener' in p:
    raise SystemExit("No-elevation patch left a privileged probe behind")
privileged.write_text(p)

# Hide privileged audio choices and make the normal Android playback-capture path explicit.
audio_screen = app / "src/main/java/net/prototux/aare/ui/AudioScreen.kt"
a = audio_screen.read_text()
a = a.replace('import rikka.shizuku.Shizuku\n', '')
a = a.replace('''    val shown = report.methods.filter { it.method != CaptureMethod.AUDIO_POLICY || setup.privileged }''',
'''    val shown = report.methods.filter { it.method == CaptureMethod.PLAYBACK_CAPTURE ||
        (it.method == CaptureMethod.AUDIO_POLICY && setup.privileged) }''')
a = a.replace('''        allowRoot = { Root.ask(ctx) { recheck() } },
        openShizuku = { ctx.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)?.let { ctx.startSafely(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
        allowShizuku = { runCatching { Shizuku.requestPermission(SHIZUKU_REQUEST) } },''',
'''        allowRoot = { },
        openShizuku = { },
        allowShizuku = { },''')
a = a.replace('''        Section(stringResource(R.string.audio_how_title)) {
            Row(verticalAlignment = Alignment.Top) {''',
'''        Section(stringResource(R.string.audio_how_title)) {
            Text("Bản này không sử dụng root hoặc Shizuku. Âm thanh dùng quyền thu âm thanh phát lại của Android; một số ứng dụng có thể không cho phép thu.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.Top) {''')
if 'Shizuku.requestPermission' in a or 'Root.ask(ctx)' in a:
    raise SystemExit("No-elevation audio UI still contains an elevation request")
audio_screen.write_text(a)


# Safe first launch on Android 15 / HyperOS: show the phone UI before starting
# foreground services, wireless discovery or screen-capture consent.
main_activity = app / "src/main/java/net/prototux/aare/ui/MainActivity.kt"
ui = main_activity.read_text()
ui = ui.replace(
    '''        if (savedInstanceState == null)
            net.prototux.aare.audio.CaptureConsentActivity.takeBackIfSilent(this, ProjectionService.state.value.audioCapture, "AARE opened")
''',
    ''
)
ui = ui.replace(
    '''    LaunchedEffect(Unit) { ProjectionService.startIdleIfEnabled(ctx); ProjectionService.probeUsb(ctx); ProjectionService.probeWireless(ctx); CertificateUpdates.refresh(ctx) }
''',
    '''    // CarAsistant safe-start: do not start a foreground service or request capture consent
    // while composing the first screen. USB attach and explicit user actions start projection.
'''
)
if "CaptureConsentActivity.takeBackIfSilent(this" in ui:
    raise SystemExit("Automatic screen-capture consent launch remains")
startup = 'LaunchedEffect(Unit) { ProjectionService.startIdleIfEnabled(ctx); ProjectionService.probeUsb(ctx); ProjectionService.probeWireless(ctx); CertificateUpdates.refresh(ctx) }'
if startup in ui:
    raise SystemExit("Automatic projection probing remains on Home startup")
main_activity.write_text(ui)

# Remove the root-control card from the user-facing settings entirely.
root_card = '                            item { RootCard(settings) }'
if root_card not in ui:
    raise SystemExit("Could not locate root settings card")
ui = ui.replace(root_card, '                            // Root controls are not part of the no-elevation build.')
main_activity.write_text(ui)

# No Shizuku provider is registered in the no-elevation APK.
manifest = app / "src/main/AndroidManifest.xml"
m = manifest.read_text()
provider = '''        <!-- Shizuku (adb rights without root): car audio including navigation voice. -->
        <provider
            android:name="rikka.shizuku.ShizukuProvider"
            android:authorities="${applicationId}.shizuku"
            android:exported="true"
            android:multiprocess="false"
            android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />

'''
if provider not in m:
    raise SystemExit("Shizuku provider block not found")
m = m.replace(provider, "")
manifest.write_text(m)

# Do not start wireless discovery automatically on a fresh install.
settings_file = app / "src/main/java/net/prototux/aare/Settings.kt"
st = settings_file.read_text()
st = st.replace('get() = prefs.getBoolean(WIRELESS_KEY, true)', 'get() = prefs.getBoolean(WIRELESS_KEY, false)')
settings_file.write_text(st)

# UPDATE_CHECK is already disabled idempotently in the replacements map above.

print("Prepared CarAsistant Standalone 0.4.4: safe first launch, no automatic service/capture startup, no Shizuku provider.")


PY
