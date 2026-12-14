package com.rg8.mobile;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

public final class PointStatusActivity extends Activity {
    static final String EXTRA_ACCURACY = "rg8.gps.accuracy";
    static final String EXTRA_AGE = "rg8.gps.age";
    static final String EXTRA_AVAILABLE = "rg8.result.available";
    static final String EXTRA_LABEL = "rg8.result.label";
    static final String EXTRA_REASON = "rg8.result.reason";
    static final String EXTRA_DZ = "rg8.result.dz";
    static final String EXTRA_DESIGN_Z = "rg8.result.designZ";
    static final String EXTRA_TOPO_Z = "rg8.result.topoZ";
    static final String EXTRA_X = "rg8.site.x";
    static final String EXTRA_Y = "rg8.site.y";

    private static final int BG = 0xff080d14;
    private static final int CARD = 0xff14202d;
    private static final int EDGE = 0xff29394a;
    private static final int CYAN = 0xff48e7df;
    private static final int TEXT = 0xffedf5f8;
    private static final int MUTED = 0xff92a5b5;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        boolean available = getIntent().getBooleanExtra(EXTRA_AVAILABLE, false);
        double accuracy = getIntent().getDoubleExtra(EXTRA_ACCURACY, -1.0);
        long age = getIntent().getLongExtra(EXTRA_AGE, -1L);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(18), dp(18), dp(24));
        scroll.addView(page);

        TextView back = text("‹   KEMBALI", 12, CYAN, true);
        back.setOnClickListener(v -> finish());
        page.addView(back, margin(0, 0, 0, 18));
        TextView eyebrow = text("LIVE INSPECTION", 9, CYAN, true);
        eyebrow.setLetterSpacing(0.15f);
        page.addView(eyebrow);
        page.addView(text("Status lokasi", 25, TEXT, true), margin(0, 6, 0, 14));

        LinearLayout result = card();
        result.addView(text(available
                ? getIntent().getStringExtra(EXTRA_LABEL).toUpperCase(Locale.ROOT)
                : "STATUS ELEVASI MENUNGGU", 20, available ? CYAN : TEXT, true));
        if (available) {
            double dz = getIntent().getDoubleExtra(EXTRA_DZ, Double.NaN);
            result.addView(text(String.format(Locale.ROOT, "DZ  %+.3f m", dz), 16, TEXT, true),
                    margin(0, 10, 0, 0));

        } else {
            result.addView(text(getIntent().getStringExtra(EXTRA_REASON) == null
                    ? "Menunggu data koordinat site."
                    : getIntent().getStringExtra(EXTRA_REASON), 12, MUTED, false),
                    margin(0, 8, 0, 0));
        }
        page.addView(result, margin(0, 0, 0, 12));

        LinearLayout location = card();
        location.addView(text("POSISI GPS", 10, CYAN, true));
        location.addView(text("Lokasi perangkat", 15, TEXT, true), margin(0, 8, 0, 0));
        String accuracyText = accuracy < 0 ? "Akurasi —" : String.format(Locale.ROOT, "Akurasi ±%.1f m", accuracy);
        String ageText = age < 0 ? "Umur posisi —" : ageLabel(age);
        location.addView(text(accuracyText + "    •    " + ageText, 11, MUTED, false),
                margin(0, 4, 0, 0));
        page.addView(location, margin(0, 0, 0, 12));

        if (available) {
            Button section = action("BUKA SECTION", v -> {
                Intent intent = new Intent(this, SectionActivity.class);
                intent.putExtra(EXTRA_X, getIntent().getDoubleExtra(EXTRA_X, Double.NaN));
                intent.putExtra(EXTRA_Y, getIntent().getDoubleExtra(EXTRA_Y, Double.NaN));
                startActivity(intent);
            });
            page.addView(section, margin(0, 4, 0, 0));
        }

        setContentView(scroll);
    }

    private String ageLabel(long seconds) {
        if (seconds < 60L) return seconds + " dtk";
        if (seconds < 3600L) return (seconds / 60L) + " mnt";
        return (seconds / 3600L) + " jam " + ((seconds % 3600L) / 60L) + " mnt";
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable background = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] {0xff172635, CARD});
        background.setCornerRadius(dp(18));
        background.setStroke(dp(1), EDGE);
        card.setBackground(background);
        return card;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button action(String value, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(value);
        button.setAllCaps(false);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setTextColor(CYAN);
        button.setBackground(cardDrawable());
        button.setOnClickListener(listener);
        return button;
    }

    private GradientDrawable cardDrawable() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(0xff123642);
        drawable.setCornerRadius(dp(13));
        drawable.setStroke(dp(1), 0xff28626c);
        return drawable;
    }

    private LinearLayout.LayoutParams margin(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
