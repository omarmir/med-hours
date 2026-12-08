package com.medhours.app;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.text.SpannableString;
import android.text.style.ReplacementSpan;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class ScreenUi {
    static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    enum Style { FILLED, TONAL, OUTLINED, TEXT }
    final Context context;
    final boolean dark;
    final int background, surface, panel, border, ink, muted, primary, onPrimary, tonal, onTonal;
    final int navigation, error, warning, warningInk, good, goodInk;
    final int paper, elevated, titleInk, dividerColor, navActive, navInactive;
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    enum Icon {
        CLOCK_TAB(0xf144e), MONTH(0xf0e18), CLOUD(0xf11f2),
        PLAY(0xf040d), PAUSE(0xf03e6), STOP(0xf0667), CANCEL(0xf015a),
        ADD(0xf0415), EDIT(0xf03eb), PREVIOUS(0xf0141), NEXT(0xf0142),
        GOOGLE(0xf02ad), UPLOAD(0xf0b7e), RESTORE(0xf099b), REFRESH(0xf0450),
        DIRECT(0xf0b57), INDIRECT(0xf16e3), CALENDAR(0xf00ed), CLOCK(0xf0150),
        BACK(0xf004d), EMAIL(0xf01f0);

        final String glyph;
        Icon(int code) { glyph = new String(Character.toChars(code)); }
    }

    ScreenUi(Context context) {
        this.context = context;
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        background = choose(0xfff7faf7, 0xff101513);
        surface = choose(0xfff7f3f9, 0xff25232a);
        panel = choose(0xffdce5df, 0xff49454f);
        border = choose(0xff79747e, 0xff938f99);
        ink = choose(0xff1c1b1f, 0xffe6e1e5);
        muted = choose(0xff626260, 0xffa4a09e);
        primary = choose(0xff126c52, 0xff74d7b6);
        onPrimary = choose(Color.WHITE, 0xff381e72);
        tonal = choose(0xffe8def8, 0xff4a4458);
        onTonal = choose(0xff1d192b, 0xffe8def8);
        navigation = choose(Color.WHITE, Color.BLACK);
        error = choose(0xffb3261e, 0xffffb4ab);
        warning = 0xffffe7a3;
        warningInk = 0xff4f3100;
        good = 0xffe5f3ed;
        goodInk = 0xff126c52;
        paper = choose(0xfffffbfe, 0xff171d1a);
        elevated = choose(0xfff3edf6, 0xff2c2831);
        titleInk = choose(0xff49454f, 0xffcac4d0);
        dividerColor = choose(0xffcac4d0, 0xff49454f);
        navActive = choose(Color.BLACK, Color.WHITE);
        navInactive = choose(0xff60646c, 0xffb0b4ba);
        iconPaint.setTypeface(Typeface.createFromAsset(context.getAssets(), "mdi.ttf"));
        iconPaint.setTextAlign(Paint.Align.CENTER);
    }

    int choose(int light, int night) { return dark ? night : light; }
    int dp(float dp) { return Math.round(dp * context.getResources().getDisplayMetrics().density); }

    LinearLayout vertical(int gap) {
        return new LinearLayout(context) {
            @Override public void onViewAdded(View child) {
                super.onViewAdded(child);
                if (gap != 0 && getChildCount() > 1 && child.getLayoutParams() instanceof LayoutParams params) {
                    params.topMargin += dp(gap);
                }
            }
        };
    }

    LinearLayout column(int gap) {
        LinearLayout result = vertical(gap);
        result.setOrientation(LinearLayout.VERTICAL);
        result.setClipChildren(false);
        result.setClipToPadding(false);
        return result;
    }

    LinearLayout row() {
        LinearLayout result = new LinearLayout(context);
        result.setOrientation(LinearLayout.HORIZONTAL);
        result.setGravity(Gravity.CENTER_VERTICAL);
        result.setClipChildren(false);
        result.setClipToPadding(false);
        return result;
    }

    TextView text(CharSequence text, float size) { return text(text, size, ink, false); }

    TextView text(CharSequence text, float size, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        float spacing = switch (Math.round(size)) {
            case 11 -> 0.5f;
            case 12 -> bold ? 0.5f : 0.4f;
            case 14 -> bold ? 0.1f : 0.25f;
            case 16 -> 0.15f;
            default -> 0;
        };
        view.setLetterSpacing(spacing / size);
        view.setIncludeFontPadding(false);
        int lineHeight = switch (Math.round(size)) {
            case 10 -> 14;
            case 11, 12 -> 16;
            case 14 -> 20;
            case 16 -> 24;
            case 22 -> 28;
            case 23, 24 -> 32;
            case 28 -> 36;
            case 36 -> 44;
            default -> Math.round(size * 1.25f);
        };
        int height = Math.round(lineHeight * context.getResources().getDisplayMetrics().scaledDensity);
        view.setMinHeight(height);
        view.setGravity(Gravity.CENTER_VERTICAL);
        Paint.FontMetricsInt metrics = view.getPaint().getFontMetricsInt();
        view.setLineSpacing(height - (metrics.descent - metrics.ascent), 1);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    TextView muted(CharSequence text, int size) { return text(text, size, muted, false); }

    Button button(String title, Style style, Runnable action) {
        return button(title, style, null, action);
    }

    Button button(String title, Style style, Icon icon, Runnable action) {
        Button view = new Button(context);
        view.setAllCaps(false);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setLetterSpacing(0.007f);
        view.setTextSize(14);
        view.setMinHeight(dp(40));
        view.setMinimumHeight(dp(40));
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setIncludeFontPadding(false);
        view.setMinimumWidth(dp(64));
        view.setPadding(dp(icon == null ? 24 : 16), 0, dp(24), 0);
        view.setStateListAnimator(null);
        buttonColors(view, style, null, null);
        label(view, title, icon);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    Button compact(Button view) {
        view.setMinimumWidth(0);
        view.setPadding(dp(8), 0, dp(8), 0);
        return view;
    }

    void buttonColors(Button view, Style style, Integer color, Integer stroke) {
        int foreground = switch (style) {
            case FILLED -> onPrimary;
            case TONAL -> onTonal;
            default -> primary;
        };
        int fill = color != null ? color : switch (style) {
            case FILLED -> primary;
            case TONAL -> tonal;
            default -> Color.TRANSPARENT;
        };
        int[] disabled = {-android.R.attr.state_enabled};
        view.setTextColor(new ColorStateList(new int[][]{disabled, new int[]{}},
            new int[]{choose(0xffa4a3a3, 0xff827c85), foreground}));
        Drawable background = shape(fill, 24, style == Style.OUTLINED ? (stroke == null ? border : stroke) : null);
        if (style != Style.TEXT) {
            android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
            states.addState(disabled, shape(style == Style.OUTLINED ? Color.TRANSPARENT : choose(0xffc5cbc6, 0xff5c5663),
                24, style == Style.OUTLINED ? choose(0xffb9bbb7, 0xff665e6a) : null));
            states.addState(new int[]{}, background);
            background = states;
        }
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(choose(0x24000000, 0x30ffffff)),
            background, shape(Color.WHITE, 24, null)));
    }

    Button segment(String title, Icon icon, boolean selected, boolean first, Runnable action) {
        Button view = button(title, Style.OUTLINED, icon, action);
        view.setSelected(selected);
        view.setPadding(dp(12), 0, dp(12), 0);
        view.setTextColor(selected ? onTonal : ink);
        GradientDrawable shape = shape(selected ? tonal : Color.TRANSPARENT, 0, border);
        float outside = dp(22);
        shape.setCornerRadii(first
            ? new float[]{outside, outside, 0, 0, 0, 0, outside, outside}
            : new float[]{0, 0, outside, outside, outside, outside, 0, 0});
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24000000), shape, null));
        return view;
    }

    void label(Button view, String title, Icon icon) {
        if (icon == null) {
            view.setText(title);
            return;
        }
        SpannableString text = new SpannableString(" " + title);
        text.setSpan(new ReplacementSpan() {
            @Override public int getSize(Paint paint, CharSequence ignored, int start, int end, Paint.FontMetricsInt fm) {
                return dp(26);
            }
            @Override public void draw(Canvas canvas, CharSequence ignored, int start, int end, float x,
                    int top, int baseline, int bottom, Paint paint) {
                drawGlyph(canvas, icon, paint.getColor(), x + dp(9), (top + bottom) / 2f, dp(18));
            }
        }, 0, 1, 0);
        view.setText(text);
        view.setContentDescription(title);
    }

    private void drawGlyph(Canvas canvas, Icon icon, int color, float x, float y, float size) {
        iconPaint.setTextSize(size);
        iconPaint.setColor(color);
        canvas.drawText(icon.glyph, x, y - (iconPaint.ascent() + iconPaint.descent()) / 2, iconPaint);
    }

    View icon(Icon icon, int color, int size) {
        return new View(context) {
            @Override protected void onDraw(Canvas canvas) {
                drawGlyph(canvas, icon, color, getWidth() / 2f, getHeight() / 2f, dp(size));
            }
        };
    }

    Button symbol(Icon icon, String description, int size, Runnable action) {
        Button view = new Button(context) {
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                drawGlyph(canvas, icon, isEnabled() ? titleInk : dividerColor, getWidth() / 2f, getHeight() / 2f, dp(size));
            }
        };
        view.setStateListAnimator(null);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24000000), null, shape(Color.WHITE, 24, null)));
        view.setContentDescription(description);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    GradientDrawable shape(int fill, int radius, Integer stroke) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(fill);
        result.setCornerRadius(dp(radius));
        if (stroke != null) result.setStroke(dp(1), stroke);
        return result;
    }

    void pad(View view, int amount) { view.setPadding(dp(amount), dp(amount), dp(amount), dp(amount)); }

    LinearLayout card(int gap, int fill, int padding) {
        LinearLayout block = column(gap);
        block.setBackground(shape(fill, 8, null));
        pad(block, padding);
        return block;
    }

    void add(LinearLayout parent, View child) {
        parent.addView(child, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    void weight(LinearLayout parent, View child, int startMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, WRAP, 1);
        params.setMarginStart(dp(startMargin));
        parent.addView(child, params);
    }

    View divider() {
        View line = new View(context);
        line.setBackgroundColor(dividerColor);
        line.setLayoutParams(new LinearLayout.LayoutParams(MATCH, dp(1)));
        return line;
    }

    LinearLayout title(String name, String subtitle) {
        LinearLayout text = column(0);
        add(text, text(name, 28));
        if (subtitle != null) add(text, muted(subtitle, 14));
        return text;
    }

    LinearLayout header(String title, String subtitle, View action) {
        LinearLayout line = row();
        weight(line, title(title, subtitle), 0);
        if (action != null) line.addView(action);
        return line;
    }

    LinearLayout rail(String value, String label, Runnable previous, Runnable next) {
        LinearLayout line = row();
        line.setBackground(shape(surface, 8, null));
        line.setElevation(dp(3));
        line.setPadding(dp(4), 0, dp(4), 0);
        line.addView(symbol(Icon.PREVIOUS, "Previous " + label, 24, previous), new LinearLayout.LayoutParams(dp(44), dp(52)));
        TextView current = text(value, 16, ink, true);
        current.setGravity(Gravity.CENTER);
        weight(line, current, 0);
        line.addView(symbol(Icon.NEXT, "Next " + label, 24, next), new LinearLayout.LayoutParams(dp(44), dp(52)));
        return line;
    }

    LinearLayout metric(String label, String value, boolean warn) {
        LinearLayout block = card(6, warn ? warning : surface, 16);
        block.setElevation(dp(3));
        add(block, text(label, 12, warn ? warningInk : muted, true));
        add(block, text(value, 24, warn ? warningInk : ink, false));
        return block;
    }

    LinearLayout empty(String label, String description) {
        LinearLayout block = card(6, background, 18);
        add(block, text(label, 16, ink, true));
        add(block, muted(description, 14));
        return block;
    }

    View tabIcon(int index, int color) {
        return icon(new Icon[]{Icon.CLOCK_TAB, Icon.MONTH, Icon.CLOUD}[index], color, 24);
    }
}
