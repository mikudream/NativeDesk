"""Validate the alpha8 APK payload, independent of the Java checkout or Gradle cache."""
import sys
from zipfile import ZipFile

with ZipFile(sys.argv[1]) as apk:
    dex = b''.join(apk.read(n) for n in apk.namelist() if n.startswith('classes') and n.endswith('.dex'))
    manifest = apk.read('AndroidManifest.xml')
    assert apk.read('assets/xposed_init').strip() == b'io.mikudream.nativedesk.hooks.NativeDeskHooks'
    for name in ('TiledPair', 'TileGeometry', 'ExternalShadeGesture', 'ExternalStatusIcons', 'ExternalNotifications', 'NotificationPanel', 'TILE_EXTERNAL_PAIR', 'EXIT_EXTERNAL_PAIR', 'GESTURE_SESSION', 'OPEN_EXTERNAL_NOTIFICATIONS', 'OPEN_EXTERNAL_CONTROL', 'BIND_NOTIFICATION_LISTENER_SERVICE'):
        assert name.encode() not in dex and name.encode('utf-16le') not in manifest and name.encode() not in manifest, name
    for name in ('ExternalStatusBar', 'STATUS_BAR_SESSION', 'LIST_EXTERNAL_TASKS', 'FOCUS_EXTERNAL_TASK', 'DockService', 'ExbDockPanel'):
        assert name.encode() in dex, name
print('PASS: removed components/IPC absent; external status-bar, task switcher and Dock present')
