package com.ccs.sprig.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.ccs.sprig.R;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

/** Shared programmatic Material 3 building blocks for the secondary workspaces; one palette, 48dp targets. */
final class SprigViews {
    static final int BACKGROUND = 0xff101411, SURFACE = 0xff191f1b, SURFACE_HIGH = 0xff222a24, OUTLINE = 0xff3a453d;
    static final int PRIMARY = 0xffb6f3c6, PRIMARY_DARK = 0xff173521, TEXT = 0xffe5ece6, MUTED = 0xff9dafa1;
    static final int ERROR = 0xffffb4ab, AMBER = 0xffeecf97;

    private SprigViews() { }

    static int dp(Context context, float value) { return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f); }

    static LinearLayout column(Context context) { LinearLayout layout = new LinearLayout(context); layout.setOrientation(LinearLayout.VERTICAL); return layout; }

    static LinearLayout row(Context context) { LinearLayout layout = new LinearLayout(context); layout.setOrientation(LinearLayout.HORIZONTAL); layout.setGravity(Gravity.CENTER_VERTICAL); return layout; }

    static TextView text(Context context, CharSequence value, float size, int color) {
        TextView view = new TextView(context);
        view.setText(value); view.setTextSize(size); view.setTextColor(color);
        return view;
    }

    static TextView mono(Context context, CharSequence value, float size, int color) {
        TextView view = text(context, value, size, color);
        view.setTypeface(Typeface.MONOSPACE); view.setTextIsSelectable(true); view.setSaveEnabled(false);
        return view;
    }

    static MaterialButton button(Context context, CharSequence title, boolean primary) {
        MaterialButton button = new MaterialButton(context);
        button.setText(title); button.setAllCaps(false); button.setTextSize(13);
        button.setCornerRadius(dp(context, 15)); button.setMinHeight(dp(context, 48)); button.setMinimumHeight(dp(context, 48));
        button.setInsetTop(0); button.setInsetBottom(0);
        button.setBackgroundTintList(ColorStateList.valueOf(primary ? PRIMARY : SURFACE_HIGH));
        button.setTextColor(primary ? PRIMARY_DARK : PRIMARY);
        return button;
    }

    static MaterialButton textButton(Context context, CharSequence title) {
        MaterialButton button = button(context, title, false);
        button.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
        button.setPadding(dp(context, 8), dp(context, 6), dp(context, 8), dp(context, 6));
        button.setMinWidth(dp(context, 48)); button.setMinimumWidth(dp(context, 48));
        return button;
    }

    static MaterialCardView card(Context context, int color, int radius) {
        MaterialCardView card = new MaterialCardView(context);
        card.setCardBackgroundColor(color); card.setRadius(dp(context, radius)); card.setCardElevation(0); card.setStrokeWidth(0);
        return card;
    }

    /** Outlined text field. Content is kept out of saved-state parcels; callers own any draft retention. */
    static TextInputLayout field(Context context, CharSequence hint, boolean mono, int lines, int maxLength) {
        TextInputLayout wrap = new TextInputLayout(context);
        wrap.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        float radius = dp(context, 13);
        wrap.setBoxCornerRadii(radius, radius, radius, radius);
        wrap.setBoxStrokeColor(OUTLINE); wrap.setBoxBackgroundColor(SURFACE);
        wrap.setDefaultHintTextColor(ColorStateList.valueOf(MUTED)); wrap.setHintTextColor(ColorStateList.valueOf(PRIMARY));
        wrap.setHint(hint);
        TextInputEditText edit = new TextInputEditText(wrap.getContext());
        edit.setTextColor(TEXT); edit.setTextSize(mono ? 12 : 14); edit.setSaveEnabled(false);
        edit.setMinLines(lines); edit.setMaxLines(lines == 1 ? 1 : Math.max(lines, 12)); edit.setGravity(Gravity.TOP | Gravity.START);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLength)});
        edit.setInputType(InputType.TYPE_CLASS_TEXT | (lines == 1 ? 0 : InputType.TYPE_TEXT_FLAG_MULTI_LINE) | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (mono) edit.setTypeface(Typeface.MONOSPACE);
        wrap.addView(edit, new LinearLayout.LayoutParams(-1, -2));
        return wrap;
    }

    /** Standard secondary screen: edge-to-edge root, a back row with the title and a scrolling content column. */
    static LinearLayout screen(androidx.appcompat.app.AppCompatActivity activity, CharSequence title) {
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(activity.getWindow(), false);
        LinearLayout root = column(activity);
        root.setBackgroundColor(BACKGROUND);
        applyInsets(root, 16);
        MaterialButton back = textButton(activity, "\u2039 " + title);
        back.setOnClickListener(v -> activity.finish());
        LinearLayout top = row(activity);
        top.addView(back, new LinearLayout.LayoutParams(0, -2, 1));
        ToolCatalog.Tool tool = ToolCatalog.forScreen(activity.getClass());
        if (tool != null) top.addView(helpButton(activity, tool), new LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48)));
        root.addView(top, new LinearLayout.LayoutParams(-1, -2));
        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.setFillViewport(true);
        LinearLayout content = column(activity);
        content.setPadding(0, 0, 0, dp(activity, 28));
        scroll.addView(content, new android.widget.FrameLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        activity.setContentView(root);
        SprigNavigation.attach(activity, SprigNavigation.TOOLS);
        return content;
    }

    /** A 48dp "?" button that explains what a tool does, when to use it and whether it contacts the target. */
    static MaterialButton helpButton(android.app.Activity activity, ToolCatalog.Tool tool) {
        MaterialButton help = textButton(activity, "");
        help.setContentDescription(activity.getString(R.string.tools_help_for, activity.getString(tool.title)));
        help.setIcon(new GlyphDrawable(GlyphDrawable.Kind.HELP, MUTED, dp(activity, 22)));
        help.setIconTint(ColorStateList.valueOf(MUTED)); help.setIconSize(dp(activity, 22)); help.setIconPadding(0);
        help.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        help.setPadding(dp(activity, 13), 0, 0, 0);
        help.setOnClickListener(v -> showHelp(activity, tool));
        return help;
    }

    static void showHelp(android.app.Activity activity, ToolCatalog.Tool tool) {
        String message = activity.getString(tool.what) + "\n\n" + activity.getString(R.string.tools_when_prefix, activity.getString(tool.when))
                + "\n\n" + activity.getString(tool.kind.label);
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(activity).setTitle(tool.title).setMessage(message)
                .setPositiveButton(R.string.common_close, null).show();
    }

    static android.widget.Spinner spinner(Context context, String[] items, int selected) {
        android.widget.Spinner spinner = new android.widget.Spinner(context);
        spinner.setAdapter(new android.widget.ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item, items));
        spinner.setSelection(Math.max(0, Math.min(items.length - 1, selected)));
        spinner.setMinimumHeight(dp(context, 48));
        return spinner;
    }

    static String value(TextInputLayout field) { return field.getEditText() == null || field.getEditText().getText() == null ? "" : field.getEditText().getText().toString(); }

    static LinearLayout.LayoutParams spaced(Context context, int width, int height, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        params.topMargin = dp(context, top);
        return params;
    }

    /** Edge-to-edge root padding that follows system bars and the keyboard. */
    static void applyInsets(View root, int horizontalDp) {
        int side = dp(root.getContext(), horizontalDp);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left + side, bars.top, bars.right + side, bars.bottom);
            return insets;
        });
    }
}
