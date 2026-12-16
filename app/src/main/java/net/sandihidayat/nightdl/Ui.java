package net.sandihidayat.nightdl;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared dark-theme programmatic-UI helpers. */
public final class Ui {
    private Ui() {}

    public static final int BG = 0xFF121212;
    public static final int SURFACE = 0xFF1E1E1E;
    public static final int SURFACE2 = 0xFF2A2A2A;
    public static final int TEXT = 0xFFE6E6E6;
    public static final int MUTED = 0xFF9E9E9E;
    public static final int ACCENT = 0xFF4FC3F7;

    public static int dp(Activity a, int dp) {
        return (int) (dp * a.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static GradientDrawable rounded(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static Button button(Activity a, String label) {
        Button b = new Button(a);
        b.setText(label);
        b.setTextColor(TEXT);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setBackground(rounded(SURFACE2, dp(a, 8)));
        b.setPadding(dp(a, 8), dp(a, 6), dp(a, 8), dp(a, 6));
        // Button's default min width (88dp) pushed toolbar buttons off narrow screens.
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(a, 40));
        b.setMinimumHeight(dp(a, 40));
        return b;
    }

    public static TextView text(Activity a, String s, float sizeSp, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        return t;
    }

    public static LinearLayout row(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, w);
    }

    public static final int TRANSPARENT = Color.TRANSPARENT;
}
