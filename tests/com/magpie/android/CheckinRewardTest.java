package com.magpie.android;

public final class CheckinRewardTest {
    private static void eq(String want, String actual) {
        if (!want.equals(actual)) {
            throw new AssertionError("want " + want + " got " + actual);
        }
    }

    public static void main(String[] args) {
        // 插件签到 message 自带单位：额度 / 积分 / tokens / 金额
        eq("额度", CheckinReward.unit("plugin:apifuli", "Apifuli", "签到成功，获得 40 额度", 40));
        eq("额度", CheckinReward.unit("plugin:xingchi", "Xingchi", "签到成功，获得 300 额度", 300));
        eq("额度", CheckinReward.unit("plugin:doubao", "豆包工作", "签到成功，获得 200 额度", 200));
        eq("积分", CheckinReward.unit("plugin:dumate", "DuMate", "签到成功 +500 积分（累计 13 天）", 500));
        eq("积分", CheckinReward.unit("plugin:loomy", "Loomy", "每日赠送积分已刷新", 200));
        eq("tokens", CheckinReward.unit("plugin:foo", "Foo", "签到成功，获得 100000 tokens", 100000));
        eq("tokens", CheckinReward.unit("plugin:foo", "Foo", "签到成功，获得 300 token 额度", 300));
        eq("$", CheckinReward.unit("plugin:foo", "Foo", "签到成功，获得 0.5 美元", 0.5));
        eq("$", CheckinReward.unit("plugin:foo", "Foo", "签到成功，获得 $1.25", 1.25));
        eq("¥", CheckinReward.unit("plugin:foo", "Foo", "签到成功，获得 5 元", 5));
        eq("次", CheckinReward.unit("plugin:foo", "Foo", "签到成功，获得 2 次抽奖", 2));

        // 文案里另有数字/单位时，优先选与本次 credit 对上的那一项
        eq("积分", CheckinReward.unit("plugin:foo", "Foo", "签到 +50 积分，另有 2 次抽奖", 50));
        eq("额度", CheckinReward.unit("plugin:foo", "Foo", "签到 +50 积分，奖励 120 额度", 120));
        eq("积分", CheckinReward.unit("plugin:foo", "Foo", "奖励 1,200 积分", 1200));

        // message 缺失/不含单位时按来源兜底
        eq("额度", CheckinReward.unit("plugin:apifuli", "Apifuli", "今日已签到", 40)); // 旧 done 文案没有单位
        eq("积分", CheckinReward.unit("workbuddy", "WorkBuddy", "", 100));
        eq("积分", CheckinReward.unit("trae", "Trae CN", "", 100));
        eq("积分", CheckinReward.unit("plugin:unknown", "Unknown", "", 10));
        eq("$", CheckinReward.unit("relay:demo", "Relay", "", 0.5));
        eq("额度", CheckinReward.unit("plugin:new", "APIFULI", "签到成功", 40));
        eq("额度", CheckinReward.unit("plugin:new2", "Xingchi", "", 300));
        eq("额度", CheckinReward.unit("plugin:new3", "豆包", "", 200));
        System.out.println("CheckinReward: units and fallbacks passed");
    }
}
