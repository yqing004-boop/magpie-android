#!/usr/bin/env python3
from pathlib import Path
import re
root = Path(__file__).parents[1] / "app/src/main/java/com/magpie/android"
def text(name):
    return (root / name).read_text(encoding="utf-8")

i18n = text("I18n.java")
assert "p0 >= '0' && p0 <= '9'" in i18n
assert "z.charAt(i - 1) >= '0' && z.charAt(i - 1) <= '9'" in i18n
native = text("NativeData.java")
assert 'I18n.format("%d 分钟后", min)' in native
assert 'I18n.format("约 %d 天后", d)' in native
assert 'I18n.format("%s重置", until)' in native
assert 'I18n.format("额度 %s过期", until)' in native
assert 'I18n.format("%s恢复", until)' in native
assert 'static String requestUnit(long n)' in native
assert 'return "запросов";' in native

for f in ("NativePageOverview.java", "NativePageUsage.java", "QuotaAgg.java", "AddProviderActivity.java"):
    s = text(f)
    assert 'unpriced + " 次调用未计价"' not in s
    assert 'retried + " 次重试后成功"' not in s
    assert 'unknownCalls + " 次不计缓存"' not in s
assert 'I18n.format("%d 个账号", accounts.size())' in text("QuotaAgg.java")
assert 'I18n.format(" · %d 个读不到", errors)' in text("QuotaAgg.java")
assert 'I18n.format("%d 次调用未计价", unpriced)' in text("NativePageOverview.java")
assert 'I18n.format("节省 %s 次请求"' in text("NativePageOverview.java")
assert 'I18n.format("%d 次不计缓存", unknownCalls)' in text("NativePageUsage.java")
assert 'I18n.format("还有 %d 次手动重置可用", left)' in text("NativePageAccounts.java")
assert 'I18n.t("平均输出速度")' in text("MinimalPageOverview.java")
assert 'I18n.t("典型输出速度")' in text("PolishedViews.java")
assert 'Console is not ready' not in text("MainActivity.java")
assert 'I18n.t("控制后台暂时无法连接")' in text("MainActivity.java")
assert '"Auto-recoveryy' not in text("AutoRevive.java")
assert 'I18n.format("保留最近 %d 天 · 每 %d 天自动归档一次"' in text("StorageActivity.java")
assert 'I18n.format("选「暂不归档」同样从今天开始计算间隔，%d 天后才会再次自动归档。"' in text("StorageActivity.java")
assert 'I18n.format("已取消：插件有 %d 条安全警告未确认", warns)' in text("PluginTools.java")
assert 'I18n.format("⏳ 正在向 %s 发起端到端连通性测试…", ref)' in text("ModelPingCard.java")
assert 'I18n.format("已识别地址，还差 Key"' not in text("PasteParse.java")
print("I18nRegressionTest: passed")
