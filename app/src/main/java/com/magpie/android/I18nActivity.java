package com.magpie.android;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;

/**
 * Base Activity that applies the in-app language preference and recreates
 * itself if the language was changed while it was stopped (e.g. from the
 * settings page).
 */
public class I18nActivity extends Activity {

    private String langAtCreate;

    @Override
    protected void attachBaseContext(Context base) {
        I18n.refresh(base);
        super.attachBaseContext(I18n.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        langAtCreate = I18n.langCode();
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        String now = I18n.langCode();
        if (langAtCreate != null && !langAtCreate.equals(now)) {
            langAtCreate = now;
            if (!isFinishing() && !isDestroyed()) {
                recreate();
            }
        }
    }
}
