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
assert "MagpieAndroid.openView('plugins')" in text, (
    "floating-ball Plugins action must call the JavaScript bridge"
)

print("BridgeThreadSafetyTest: 2 checks passed")
