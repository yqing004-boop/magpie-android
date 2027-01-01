#!/usr/bin/env python3
"""Regression check for the Magpie WebView JavaScript bridge thread boundary."""

from pathlib import Path


source = Path(__file__).parents[1] / "app/src/main/java/com/magpie/android/MainActivity.java"
text = source.read_text(encoding="utf-8")
method = text.split("public void openView(final String view)", 1)[1].split(
    "public void openE2SciLogin()", 1
)[0]

post_ui = method.index("runOnUiThread(")
validate = method.index("if (!bridgeAllowed())")
dispatch = method.index("openViewFromWeb(v)")

assert post_ui < validate < dispatch, (
    "openView must post to the UI thread before bridgeAllowed reads WebView.getUrl()"
)
assert "MagpieAndroid.openView(it.v)" in text, (
    "floating-ball page entries must call the openView bridge"
)

# 悬浮球快捷菜单：八个入口，第一个是回原生界面，其余七个必须是网页真实 view 名。
menu = text.split("final String[][] items = {", 1)[1].split("};", 1)[0]
entries = [line.strip() for line in menu.splitlines() if line.strip().startswith("{")]
assert len(entries) == 8, "floating-ball menu must have 8 entries, got %d" % len(entries)
assert entries[0].startswith('{"exit"'), "Leave console must be the first entry"
for view in ("providers", "routing", "groups", "gateway", "usage", "masking", "plugins"):
    assert '"%s"' % view in menu, "menu is missing the %s view" % view

# 「退出后台」必须经桥回主线程，避免又一次跨线程读 WebView。
exit_method = text.split("public void exitConsole()", 1)[1].split("public void openE2SciLogin()", 1)[0]
assert exit_method.index("runOnUiThread(") < exit_method.index("bridgeAllowed()"), (
    "exitConsole must post to the UI thread before bridgeAllowed"
)
assert "private void leaveConsole()" in text, "exitConsole must return to NativeHome"

print("BridgeThreadSafetyTest: 5 checks passed")
