package com.rg8.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.widget.Button;

/** Shared restrained light, border and touch feedback for field navigation. */
public final class FieldUiStyle {
    private FieldUiStyle() { }

    public static void button(Context context, Button button, boolean selected) {
        float density = context.getResources().getDisplayMetrics().density;
        GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                selected ? new int[] {0xff194c56, 0xff102b38} : new int[] {0xff172734, 0xff101b27});
        background.setCornerRadius(11 * density);
        background.setStroke(Math.max(1, Math.round(density)), selected ? 0xff347c84 : 0xff2c4558);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xffffffff);
        mask.setCornerRadius(11 * density);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x5548e7df), background, mask));
        button.setTextColor(new ColorStateList(new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {0xff617582, selected ? 0xff54ece3 : 0xffb4c6d2}));
        button.setAllCaps(false);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setElevation(2 * density);
        button.setMinimumWidth(0);
        button.setMinWidth(0);
    }
}
