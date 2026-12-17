"""Verify the APK contains the explicit per-monitor picker route and its checked fallback."""
import sys
from zipfile import ZipFile
with ZipFile(sys.argv[1]) as z:
    dex = b''.join(z.read(n) for n in z.namelist() if n.startswith('classes') and n.endswith('.dex'))
for name in ('ModePrompt','LIST_MODE_MONITORS','REOPEN_MODE_PICKER','showConnectionDialog','RESET_MONITOR','SET_MONITOR_MODE','getExternalDisplayConnectionPreference','uniqueIds','no_pending','DockRebindState','softReplug'):
    assert name.encode() in dex, name
print('PASS: connected monitor list, native picker, direct mode switch, softReplug, DockRebindState and reset fallback packaged')
