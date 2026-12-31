package com.magpie.android;

import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 「全部模型」弹窗：按供应商分组展示模型，支持搜索、刷新和勾选对 Agent 开放的模型。
 *
 * <p>勾选先记为本地草稿，点底部「保存」才按供应商写回
 * {@code POST /api/provider/save}；刷新只重新拉取模型列表，不丢弃未保存的勾选。
 */
final class AllModelsSheet {

    private final NativeHome host;
    private final Ui ui;
    private final Runnable onSaved;

    private Dialog dialog;
    private LinearLayout list;
    private ScrollView scroll;
    private EditText searchIn;
    private TextView countText;
    private TextView refreshLabel;
    private TextView saveLabel;
    private LinearLayout refreshBtn;
    private TextView saveBtn;

    private JSONArray providers;
    /** provider id → 当前勾选的模型 id。 */
    private final Map<String, Set<String>> selected = new LinkedHashMap<>();
    /** provider id → 服务端当前对 Agent 开放的模型 id（用来判断哪些供应商改过）。 */
    private final Map<String, Set<String>> baseline = new LinkedHashMap<>();

    private boolean busy;
    private String lastRenderedQuery;

    private AllModelsSheet(NativeHome host, Ui ui, Runnable onSaved) {
        this.host = host;
        this.ui = ui;
        this.onSaved = onSaved;
    }

    static void show(NativeHome host, Ui ui, JSONObject data, Runnable onSaved) {
        if (host == null || ui == null || data == null) {
            return;
        }
        AllModelsSheet sheet = new AllModelsSheet(host, ui, onSaved);
        sheet.applyProviders(data, false);
        sheet.buildAndShow();
    }

    private void buildAndShow() {
        dialog = new Dialog(host, R.style.Theme_Magpie_Sheet);
        LinearLayout root = ui.column();
        GradientDrawable bg = ui.round(ui.pageBg(), 28);
        bg.setCornerRadii(new float[]{
                ui.dp(28), ui.dp(28), ui.dp(28), ui.dp(28), 0, 0, 0, 0});
        root.setBackground(bg);

        // 标题 + 刷新按钮
        LinearLayout titleRow = ui.row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), 0);
        TextView title = ui.text("全部模型", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        titleRow.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        refreshBtn = ui.row();
        refreshBtn.setGravity(Gravity.CENTER_VERTICAL);
        refreshBtn.setPadding(ui.dp(10), ui.dp(7), ui.dp(11), ui.dp(7));
        GradientDrawable rbg = ui.roundStroke(
                ui.col(M3.SURFACE_CONTAINER_LOWEST), 999, ui.col(M3.OUTLINE_VARIANT), 1f);
        ui.pressable(refreshBtn, rbg, ui.rippleOn(rbg));
        ImageView refreshIcon = ui.icon(R.drawable.ic_rotate_cw, M3.PRIMARY, 14f);
        refreshBtn.addView(refreshIcon, new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14)));
        refreshLabel = ui.text("刷新", 12.5f, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams rlp = ui.wrap();
        rlp.leftMargin = ui.dp(5);
        refreshBtn.addView(refreshLabel, rlp);
        refreshBtn.setOnClickListener(v -> refreshModels());
        titleRow.addView(refreshBtn, ui.wrap());
        root.addView(titleRow);

        TextView sub = ui.text("显示名 / provider id / 模型 id · 全收写法",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        sub.setPadding(ui.dp(16), ui.dp(6), ui.dp(16), 0);
        root.addView(sub);

        // 搜索框 + 搜索按钮
        LinearLayout searchRow = ui.row();
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(10));

        searchIn = new EditText(host);
        searchIn.setHint(I18n.t("搜索模型名 / provider id / 模型 id…"));
        searchIn.setSingleLine(true);
        searchIn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13.5f));
        searchIn.setTextColor(ui.col(M3.ON_SURFACE));
        searchIn.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        searchIn.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 999,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        searchIn.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        searchRow.addView(searchIn, new LinearLayout.LayoutParams(
                0, ui.dp(42), 1f));

        final TextView searchBtn = ui.text("搜索", Ui.SP_BODY, M3.ON_SURFACE, true);
        searchBtn.setGravity(Gravity.CENTER);
        searchBtn.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        GradientDrawable sbg = ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 999,
                ui.col(M3.OUTLINE), 1f);
        ui.pressable(searchBtn, sbg, ui.rippleOn(sbg));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40));
        slp.leftMargin = ui.dp(8);
        searchRow.addView(searchBtn, slp);
        root.addView(searchRow);

        scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        list = ui.column();
        list.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(16));
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        View divider = new View(host);
        divider.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
        root.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1))));

        LinearLayout bottom = ui.row();
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(12));

        LinearLayout countBox = ui.column();
        countText = ui.text("", 13.5f, M3.ON_SURFACE, true);
        countBox.addView(countText);
        TextView countSub = ui.text("未勾选的不会提供给 Agent",
                10.5f, M3.ON_SURFACE_VARIANT, false);
        countSub.setLayoutParams(ui.matchWrap(2));
        countBox.addView(countSub);
        bottom.addView(countBox, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout actions = ui.row();
        actions.setGravity(Gravity.CENTER_VERTICAL);
        TextView cancel = ui.text("取消", 13.5f, M3.ON_SURFACE, true);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(ui.dp(10), ui.dp(9), ui.dp(10), ui.dp(9));
        cancel.setMinHeight(ui.dp(38));
        cancel.setClickable(true);
        cancel.setFocusable(true);
        cancel.setOnClickListener(v -> dialog.dismiss());
        ui.autoPressScale(cancel);
        actions.addView(cancel, ui.wrap());

        saveBtn = ui.text("保存", 14f, M3.ON_PRIMARY, true);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setMinHeight(ui.dp(38));
        saveBtn.setMinWidth(ui.dp(72));
        saveBtn.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        GradientDrawable svg = ui.round(ui.col(M3.PRIMARY), 12f);
        ui.pressable(saveBtn, svg, ui.rippleOn(svg));
        saveLabel = saveBtn;
        saveBtn.setOnClickListener(v -> saveSelection());
        LinearLayout.LayoutParams svlp = ui.wrap();
        svlp.leftMargin = ui.dp(6);
        actions.addView(saveBtn, svlp);
        bottom.addView(actions, ui.wrap());
        root.addView(bottom);

        // 返回键：搜索中先清空搜索并收起键盘；否则关闭弹层
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode != android.view.KeyEvent.KEYCODE_BACK) {
                return false;
            }
            if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager)
                                host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
                if (searchIn.getText().length() > 0) {
                    searchIn.setText("");
                    searchIn.clearFocus();
                    if (imm != null) {
                        imm.hideSoftInputFromWindow(searchIn.getWindowToken(), 0);
                    }
                } else if (searchIn.hasFocus()) {
                    searchIn.clearFocus();
                    if (imm != null) {
                        imm.hideSoftInputFromWindow(searchIn.getWindowToken(), 0);
                    }
                } else {
                    d.dismiss();
                }
            }
            return true;
        });

        // 搜索：输入即过滤，清空恢复全部
        searchIn.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                applySearch();
            }
        });
        searchBtn.setOnClickListener(v -> {
            lastRenderedQuery = null;
            applySearch();
        });
        searchIn.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        searchIn.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                lastRenderedQuery = null;
                applySearch();
                return true;
            }
            return false;
        });

        renderList("");
        lastRenderedQuery = "";
        updateCount();
        ui.showBottomSheet(dialog, root, true);
    }

    private void applySearch() {
        if (searchIn == null || list == null) {
            return;
        }
        String q = searchIn.getText().toString().trim();
        if (q.equals(lastRenderedQuery)) {
            return;
        }
        lastRenderedQuery = q;
        renderList(q);
        if (scroll != null) {
            scroll.post(() -> scroll.scrollTo(0, 0));
        }
    }

    private void refreshModels() {
        if (busy) {
            return;
        }
        setBusy(true, false);
        host.bg(() -> {
            MagpieApi.Result r = MagpieApi.providersWait(host);
            host.post(() -> {
                if (!dialog.isShowing()) {
                    return;
                }
                setBusy(false, false);
                if (!r.ok()) {
                    toast("刷新模型失败：" + r.why());
                    return;
                }
                JSONObject parsed = r.json();
                if (parsed == null) {
                    toast("模型列表解析失败");
                    return;
                }
                applyProviders(parsed, true);
                lastRenderedQuery = null;
                applySearch();
                updateCount();
            });
        });
    }

    private void saveSelection() {
        if (busy) {
            return;
        }
        List<JSONObject> bodies = new ArrayList<>();
        for (int i = 0; i < providers.length(); i++) {
            JSONObject p = NativeData.at(providers, i);
            if (p == null) {
                continue;
            }
            String pid = NativeData.str(p, "id", "");
            Set<String> current = selected.get(pid);
            if (current == null) {
                current = new HashSet<>();
            }
            Set<String> base = baseline.get(pid);
            if (base == null) {
                base = new HashSet<>();
            }
            if (current.equals(base)) {
                continue;
            }
            JSONObject body = buildSaveBody(p, current);
            if (body != null) {
                bodies.add(body);
            }
        }
        if (bodies.isEmpty()) {
            toast("没有改动");
            dialog.dismiss();
            return;
        }
        setBusy(true, true);
        final List<JSONObject> batch = bodies;
        host.bg(() -> {
            MagpieApi.Result fail = null;
            for (JSONObject body : batch) {
                MagpieApi.Result r = MagpieApi.post(
                        host, "/api/provider/save", body.toString(), MagpieApi.WRITE_MS);
                if (!r.ok()) {
                    fail = r;
                    break;
                }
            }
            JSONObject latest = null;
            if (fail != null) {
                MagpieApi.Result r = MagpieApi.providersFull(host);
                if (r.ok()) {
                    latest = r.json();
                }
            }
            final MagpieApi.Result f = fail;
            final JSONObject refreshed = latest;
            host.post(() -> {
                setBusy(false, false);
                if (f != null) {
                    toast("保存失败：" + f.why());
                    if (refreshed != null && dialog.isShowing()) {
                        applyProviders(refreshed, false);
                        lastRenderedQuery = null;
                        applySearch();
                        updateCount();
                    }
                    return;
                }
                if (dialog.isShowing()) {
                    dialog.dismiss();
                }
                toast("模型设置已保存");
                if (onSaved != null) {
                    onSaved.run();
                }
            });
        });
    }

    private void setBusy(boolean b, boolean saving) {
        busy = b;
        if (refreshBtn != null) {
            refreshBtn.setEnabled(!b);
            refreshBtn.setAlpha(b ? 0.55f : 1f);
        }
        if (saveBtn != null) {
            saveBtn.setEnabled(!b);
            saveBtn.setAlpha(b ? 0.55f : 1f);
        }
        if (refreshLabel != null) {
            refreshLabel.setText(I18n.t(b && !saving ? "刷新中…" : "刷新"));
        }
        if (saveLabel != null) {
            saveLabel.setText(I18n.t(b && saving ? "保存中…" : "保存"));
        }
    }

    private JSONObject buildSaveBody(JSONObject provider, Set<String> current) {
        JSONObject body = new JSONObject();
        String[] fields = {"name", "preset", "chat", "responses", "anthropic",
                "gemini", "decide", "catalog", "baseAPI", "headers", "extraBody",
                "replyHeaders", "passHeaders", "searches", "pinUpstream",
                "unredacted", "countFree", "billing", "fallback", "proxy",
                "accountProxies", "balanceURL", "balancePath", "balanceMethod",
                "modelsURL", "hiddenDrawers", "hiddenVideomakers",
                "hiddenApiModels", "contexts", "maxImages", "zhipuTeam",
                "vertex", "quotaGroups", "mediaURL", "mediaAPI"};
        try {
            for (String f : fields) {
                if (provider.has(f) && !provider.isNull(f)) {
                    body.put(f, provider.get(f));
                }
            }
            body.put("id", NativeData.str(provider, "id", ""));
            body.put("unlisted", provider.optBoolean("unlisted", false));
            body.put("bestInFamily", provider.optBoolean("bestInFamily", false));
            body.put("freeOnly", provider.optBoolean("freeOnly", false));
            JSONArray models = new JSONArray();
            JSONArray all = NativeData.arr(provider, "models");
            for (int i = 0; i < all.length(); i++) {
                JSONObject m = NativeData.at(all, i);
                if (m == null) {
                    continue;
                }
                String mid = NativeData.str(m, "id", "");
                if (!mid.isEmpty() && current.contains(mid)) {
                    models.put(mid);
                }
            }
            body.put("models", models);
            body.put("noModels", models.length() == 0);
        } catch (Exception ignored) {
            return null;
        }
        return body;
    }

    /**
     * 应用一份 /api/providers 数据。
     *
     * @param preserveDraft true 时保留已有勾选（刷新模型列表用）；新出现的模型按服务端 on 状态初始化
     */
    private void applyProviders(JSONObject data, boolean preserveDraft) {
        JSONArray next = NativeData.arr(data, "providers");
        Map<String, Set<String>> oldChecked = new LinkedHashMap<>();
        Map<String, Set<String>> oldKnown = new LinkedHashMap<>();
        if (preserveDraft) {
            for (Map.Entry<String, Set<String>> e : selected.entrySet()) {
                oldChecked.put(e.getKey(), new HashSet<>(e.getValue()));
            }
            if (providers != null) {
                for (int i = 0; i < providers.length(); i++) {
                    JSONObject p = NativeData.at(providers, i);
                    if (p == null) {
                        continue;
                    }
                    String pid = NativeData.str(p, "id", "");
                    Set<String> ids = new HashSet<>();
                    JSONArray ms = NativeData.arr(p, "models");
                    for (int k = 0; k < ms.length(); k++) {
                        JSONObject m = NativeData.at(ms, k);
                        if (m != null) {
                            String mid = NativeData.str(m, "id", "");
                            if (!mid.isEmpty()) {
                                ids.add(mid);
                            }
                        }
                    }
                    oldKnown.put(pid, ids);
                }
            }
        }
        Map<String, Set<String>> newSelected = new LinkedHashMap<>();
        Map<String, Set<String>> newBaseline = new LinkedHashMap<>();
        for (int i = 0; i < next.length(); i++) {
            JSONObject p = NativeData.at(next, i);
            if (p == null) {
                continue;
            }
            String pid = NativeData.str(p, "id", "");
            Set<String> base = new HashSet<>();
            Set<String> check = new HashSet<>();
            Set<String> old = oldChecked.get(pid);
            Set<String> known = oldKnown.get(pid);
            JSONArray ms = NativeData.arr(p, "models");
            for (int k = 0; k < ms.length(); k++) {
                JSONObject m = NativeData.at(ms, k);
                if (m == null) {
                    continue;
                }
                String mid = NativeData.str(m, "id", "");
                if (mid.isEmpty()) {
                    continue;
                }
                boolean on = m.optBoolean("on", false);
                if (on) {
                    base.add(mid);
                }
                boolean checked;
                if (preserveDraft && old != null && known != null && known.contains(mid)) {
                    checked = old.contains(mid);
                } else {
                    checked = on;
                }
                if (checked) {
                    check.add(mid);
                }
            }
            newBaseline.put(pid, base);
            newSelected.put(pid, check);
        }
        providers = next;
        baseline.clear();
        baseline.putAll(newBaseline);
        selected.clear();
        selected.putAll(newSelected);
    }

    private Set<String> selectedOf(String pid) {
        Set<String> set = selected.get(pid);
        if (set == null) {
            set = new HashSet<>();
            selected.put(pid, set);
        }
        return set;
    }

    private void updateCount() {
        if (countText == null || providers == null) {
            return;
        }
        int n = 0;
        for (int i = 0; i < providers.length(); i++) {
            JSONObject p = NativeData.at(providers, i);
            if (p == null) {
                continue;
            }
            Set<String> set = selected.get(NativeData.str(p, "id", ""));
            if (set != null) {
                n += set.size();
            }
        }
        countText.setText(I18n.t("已选 " + n + " 个模型"));
    }

    private void renderList(String query) {
        if (list == null || providers == null) {
            return;
        }
        list.removeAllViews();
        String q = query == null ? "" : query.trim();
        String ql = q.toLowerCase(java.util.Locale.US);
        boolean any = false;
        for (int i = 0; i < providers.length(); i++) {
            JSONObject p = NativeData.at(providers, i);
            if (p == null) {
                continue;
            }
            String pid = NativeData.str(p, "id", "");
            String pname = NativeData.str(p, "name", pid);
            JSONArray models = NativeData.arr(p, "models");
            boolean providerHit = !ql.isEmpty() && (
                    pname.toLowerCase(java.util.Locale.US).contains(ql)
                            || pid.toLowerCase(java.util.Locale.US).contains(ql));
            JSONArray filtered = new JSONArray();
            if (ql.isEmpty() || providerHit) {
                for (int k = 0; k < models.length(); k++) {
                    JSONObject m = NativeData.at(models, k);
                    if (m != null) {
                        filtered.put(m);
                    }
                }
            } else {
                for (int k = 0; k < models.length(); k++) {
                    JSONObject m = NativeData.at(models, k);
                    if (m == null) {
                        continue;
                    }
                    String mid = NativeData.str(m, "id", "?");
                    String mname = NativeData.str(m, "name", "");
                    if (mname.isEmpty()) {
                        mname = mid;
                    }
                    if (mname.toLowerCase(java.util.Locale.US).contains(ql)
                            || mid.toLowerCase(java.util.Locale.US).contains(ql)
                            || (pid + "/" + mid).toLowerCase(java.util.Locale.US).contains(ql)) {
                        filtered.put(m);
                    }
                }
            }
            if (ql.isEmpty() || providerHit || filtered.length() > 0) {
                any = true;
                list.addView(providerBlock(pid, pname, filtered));
            }
        }
        if (!any) {
            TextView empty = ui.text("没有找到匹配「" + q + "」的模型", Ui.SP_BODY,
                    M3.ON_SURFACE_VARIANT, false);
            empty.setPadding(ui.dp(8), ui.dp(24), ui.dp(8), ui.dp(8));
            list.addView(empty);
        }
    }

    /** 一家供应商的模型块：标题行（显示名 + provider id + 全收写法）+ 带勾选框的模型行。 */
    private View providerBlock(String pid, String pname, JSONArray models) {
        LinearLayout card = ui.column();
        ui.glowCard(card, ui.glowStroke(ui.col(M3.SURFACE_CONTAINER), 16,
                ui.col(M3.OUTLINE_VARIANT), 1));
        int pad = ui.dp(12);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = ui.matchWrap(8);
        lp.leftMargin = ui.dp(2);
        lp.rightMargin = ui.dp(2);
        card.setLayoutParams(lp);

        LinearLayout head = ui.row();
        TextView t = ui.text(pname, Ui.SP_TITLE, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView wild = ui.mono(pid + "/*", Ui.SP_TINY, M3.PRIMARY);
        wild.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    host.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("magpie", pid + "/*"));
            }
            toast("已复制 " + pid + "/*");
        });
        head.addView(wild);
        card.addView(head);

        TextView pidLine = ui.mono("provider id: " + pid, Ui.SP_TINY, M3.ON_SURFACE_VARIANT);
        pidLine.setLayoutParams(ui.matchWrap(3));
        card.addView(pidLine);

        if (models.length() == 0) {
            TextView none = ui.text("（没有模型）", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
            none.setLayoutParams(ui.matchWrap(6));
            card.addView(none);
            return card;
        }

        for (int i = 0; i < models.length(); i++) {
            JSONObject m = NativeData.at(models, i);
            if (m == null) {
                continue;
            }
            String mid = NativeData.str(m, "id", "?");
            String mname = NativeData.str(m, "name", "");
            if (mname.isEmpty()) {
                mname = mid;
            }
            card.addView(modelRow(pid, mname, mid, m));
        }
        return card;
    }

    /**
     * 一个可勾选的模型行：左边勾选框，右边上行名称 + 倍率/免费，下行模型 id + 能力胶囊。
     * 点整行切换勾选；长按复制完整引用 {@code pid/mid}。
     */
    private View modelRow(final String pid, String mname, final String mid, JSONObject m) {
        final Set<String> sel = selectedOf(pid);
        final boolean on = sel.contains(mid);

        final LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(10), ui.dp(9), ui.dp(9), ui.dp(9));
        LinearLayout.LayoutParams rlp = ui.matchWrap(7);
        row.setLayoutParams(rlp);
        row.setClickable(true);
        row.setFocusable(true);

        final RoundCheck check = RoundCheck.make(host, ui, on, 21);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(21), ui.dp(21));
        clp.rightMargin = ui.dp(10);
        row.addView(check, clp);

        LinearLayout main = ui.column();
        row.addView(main, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView mn = ui.text(mname, 14.5f, M3.ON_SURFACE, true);
        mn.setSingleLine(true);
        mn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(mn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        double rate = NativeData.dec(m, "rate");
        if (rate > 0) {
            TextView r = ui.mono(rateText(rate) + "×", 11.5f, M3.PRIMARY);
            LinearLayout.LayoutParams rateLp = ui.wrap();
            rateLp.leftMargin = ui.dp(6);
            top.addView(r, rateLp);
        }
        if (NativeData.flag(m, "free")) {
            top.addView(capPill("免费", M3.TERTIARY_CONTAINER, M3.ON_TERTIARY_CONTAINER));
        }
        main.addView(top);

        LinearLayout line2 = ui.row();
        line2.setGravity(Gravity.CENTER_VERTICAL);
        line2.setLayoutParams(ui.matchWrap(4));
        TextView mi = ui.mono(mid, 11f, M3.ON_SURFACE_VARIANT);
        mi.setSingleLine(true);
        mi.setEllipsize(android.text.TextUtils.TruncateAt.END);
        line2.addView(mi, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout caps = ui.row();
        caps.setGravity(Gravity.CENTER_VERTICAL);
        if (NativeData.flag(m, "images")) {
            caps.addView(capPill("视觉", M3.SECONDARY_CONTAINER, M3.ON_SECONDARY_CONTAINER));
        }
        JSONArray efforts = NativeData.arr(m, "efforts");
        if (efforts.length() > 0) {
            caps.addView(capPill("推理", M3.PRIMARY_CONTAINER, M3.ON_PRIMARY_CONTAINER));
        }
        String kind = NativeData.str(m, "kind", "");
        if ("image".equalsIgnoreCase(kind)) {
            caps.addView(capPill("生图", M3.ERROR_CONTAINER, M3.ON_ERROR_CONTAINER));
        } else if ("video".equalsIgnoreCase(kind)) {
            caps.addView(capPill("生视频", M3.ERROR_CONTAINER, M3.ON_ERROR_CONTAINER));
        }
        if (caps.getChildCount() > 0) {
            line2.addView(caps, ui.wrap());
        }
        main.addView(line2);

        applyRowStyle(row, check, on);
        Motion.pressQuiet(row, 0.985f);
        row.setOnClickListener(v -> {
            if (busy) {
                return;
            }
            boolean now = !sel.contains(mid);
            if (now) {
                sel.add(mid);
            } else {
                sel.remove(mid);
            }
            applyRowStyle(row, check, now);
            updateCount();
        });
        row.setOnLongClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    host.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("magpie", pid + "/" + mid));
            }
            toast("已复制 " + pid + "/" + mid);
            return true;
        });
        return row;
    }

    private void applyRowStyle(LinearLayout row, RoundCheck check, boolean on) {
        if (on) {
            row.setBackground(ui.roundStroke(ui.col(M3.PRIMARY_CONTAINER), 12f,
                    ui.col(M3.PRIMARY), 1f));
        } else {
            row.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 12f));
        }
        check.setChecked(on);
    }

    private View capPill(String s, int bg, int fg) {
        TextView t = ui.text(s, Ui.SP_TINY, fg, true);
        t.setBackground(ui.round(ui.col(bg), 999));
        int px = ui.dp(6), py = ui.dp(2);
        t.setPadding(px, py, px, py);
        LinearLayout.LayoutParams lp = ui.wrap();
        lp.leftMargin = ui.dp(4);
        t.setLayoutParams(lp);
        return t;
    }

    private String rateText(double rate) {
        if (rate >= 100) {
            return String.valueOf(Math.round(rate));
        }
        String s = I18n.format(java.util.Locale.US, "%.2f", rate);
        while (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private void toast(String s) {
        I18n.toast(host, s, android.widget.Toast.LENGTH_SHORT).show();
    }
}
