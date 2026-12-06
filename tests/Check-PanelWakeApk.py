"""Verify the handset blackout is an app window, not a panel power or global input hook."""
import struct, sys
from zipfile import ZipFile
with ZipFile(sys.argv[1]) as apk:
    dexes=[apk.read(n) for n in apk.namelist() if n.startswith('classes') and n.endswith('.dex')]
code=b''.join(dexes)
strings=set()
for dex in dexes:
    count,base=struct.unpack_from('<II',dex,56)
    for index in range(count):
        offset=struct.unpack_from('<I',dex,base+4*index)[0]
        while dex[offset]&128: offset+=1
        strings.add(dex[offset+1:dex.index(0,offset+1)])
for s in ('HandsetPanelControl','HandsetBlackoutWindow','onDoubleTap'):
    assert s.encode() in code,s
for s in ('HandsetPanelPower','HANDSET_PANEL_POWER','requestDisplayPower','interceptKeyBeforeQueueing','HandsetTapGuard','/dev/input/event7','dismissKeyguard','requestDismissKeyguard','goToSleep','lockNow','newWakeLock'):
    assert s.encode() not in strings and not any(v.endswith(('/'+s+';').encode()) for v in strings),s
print('PASS: handset blackout window packaged; hardware power, wake-key hook, wakelock and lock actions absent')
