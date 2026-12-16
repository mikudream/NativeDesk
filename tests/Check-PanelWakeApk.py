"""Verify the handset blackout is an app window, not a panel power or global input hook."""
import struct, sys
from zipfile import ZipFile

def extract_strings(dex):
    count, base = struct.unpack_from('<II', dex, 56)
    out = set()
    for index in range(count):
        offset = struct.unpack_from('<I', dex, base + 4 * index)[0]
        while dex[offset] & 128:
            offset += 1
        out.add(dex[offset + 1:dex.index(0, offset + 1)])
    return out

with ZipFile(sys.argv[1]) as apk:
    dexes = [apk.read(n) for n in apk.namelist() if n.startswith('classes') and n.endswith('.dex')]
code = b''.join(dexes)
all_strings = set()
project_strings = set()
for dex in dexes:
    s = extract_strings(dex)
    all_strings.update(s)
    if any(v.startswith(b'Lio/mikudream/nativedesk/') for v in s):
        project_strings.update(s)

for s in ('HandsetPanelControl', 'HandsetBlackoutWindow', 'onDoubleTap'):
    assert s.encode() in code, s
for s in ('HandsetPanelPower', 'HANDSET_PANEL_POWER', 'requestDisplayPower', 'interceptKeyBeforeQueueing', 'HandsetTapGuard', '/dev/input/event7', 'dismissKeyguard', 'requestDismissKeyguard', 'goToSleep', 'lockNow'):
    assert s.encode() not in all_strings and not any(v.endswith(('/' + s + ';').encode()) for v in all_strings), s
assert b'newWakeLock' not in project_strings and not any(v.endswith(b'/newWakeLock;') for v in project_strings), 'newWakeLock'
print('PASS: handset blackout window packaged; hardware power, wake-key hook, wakelock and lock actions absent')
