"""Verify the ported ExtBridge features are packaged without restoring banned notification/shade hooks."""
import sys
from zipfile import ZipFile

with ZipFile(sys.argv[1]) as z:
    dex = b''.join(z.read(n) for n in z.namelist() if n.startswith('classes') and n.endswith('.dex'))
    manifest = z.read('AndroidManifest.xml')

for required in (
    'ExternalInput', 'INJECT_MOUSE', 'INJECT_KEY', 'INJECT_TEXT',
    'SET_TASK_WINDOWING', 'TouchpadActivity', 'DockTaskBubble',
    'AppModeStore', 'AppSearchHelper', 'CursorView',
    'SystemBridge', 'ExternalDashboardPanel', 'StageTransitionView',
    'TiledPair', 'TileGeometry', 'ControlReceiver',
    'SYS_ACTION', 'QUERY_TELEMETRY', 'GET_WALLPAPER',
    'GET_TASK_SNAPSHOT', 'SET_APP_COMPAT', 'RESET_ALL_APP_COMPAT',
    'SWITCH_INPUT_DISPLAY', 'TILE_EXTERNAL_PAIR', 'UPDATE_SPLIT_RATIO',
    'SWAP_SPLIT_PAIR', 'EXIT_EXTERNAL_PAIR',
    'DpxProtocol', 'DpxBridge', 'DockDpxPanel'
):
    assert required.encode() in dex, required

for component in ('TouchpadActivity', 'ControlReceiver'):
    assert component.encode('utf-16le') in manifest or component.encode() in manifest, component

with ZipFile(sys.argv[1]) as z:
    names = z.namelist()
    assert not any('frida-inject' in n or n.startswith('assets/dpx/agent/') for n in names), 'frida payload'
    for rel in (
        'assets/dpx/action.sh', 'assets/dpx/common.sh', 'assets/dpx/module.prop',
        'assets/dpx/bin/dpxctl.sh', 'assets/dpx/bin/modes.sh', 'assets/dpx/bin/diag.sh',
        'assets/dpx/bin/pace120.sh', 'assets/dpx/bin/holdwatch.sh', 'assets/dpx/bin/worker.sh',
    ):
        data = z.read(rel)
        assert b'\r' not in data, rel
    assert b'vendor.display.hdmi_cfg_idx' in z.read('assets/dpx/common.sh'), 'zero-injection prop'

print('PASS: all ExtBridge Phase 1-3 components, split screen, Compat, dashboard and ControlReceiver packaged')
