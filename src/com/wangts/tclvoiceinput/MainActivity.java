package com.wangts.tclvoiceinput;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * TV D-pad friendly settings, status dashboard, and live voice-input test console.
 */
public class MainActivity extends Activity {

    private static final int WHITE = 0xfff3f8fb, SOFT = 0xffabc1cb, MINT = 0xff86edcf;
    private static final int PANEL = 0xff1e3340, DARK = 0xff0c2725;
    private float mScale;
    private LinearLayout mHome, mSettings;
    private Button mMore, mSetup;
    private TextView mHint, mModeSummary;
    private TextView mStatusA11y;
    private TextView mStatusWalleve;
    private TextView mStatusContext;
    private Button mBtnMode;
    private Button mBtnStripPunct;
    private Button mBtnReplaceMode;
    private Button mBtnYoutubeDirect;
    private Button mBtnToast;
    private EditText mTestInput;
    private ScrollView mLogs;
    private TextView mLogView;

    private final BroadcastReceiver mUiReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshUi();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        refreshUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter();
        f.addAction(Prefs.ACTION_LOG_UPDATED);
        f.addAction(Prefs.ACTION_SYNC_STATE);
        registerReceiver(mUiReceiver, f);
        WalleveController.ensureWalleveServiceStarted(this);
        Prefs.notifySync(this);
        refreshUi();
    }

    @Override
    protected void onPause() {
        try {
            unregisterReceiver(mUiReceiver);
        } catch (Throwable ignored) {}
        super.onPause();
    }

    private String versionLabel() {
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return version == null ? "" : "   v" + version;
        } catch (PackageManager.NameNotFoundException ignored) {
            return "";
        }
    }

    private void buildUi() {
        // Use the same 1280 x 720 design grid regardless of TV pixel density.
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        mScale = Math.min(metrics.widthPixels / 1280f, metrics.heightPixels / 720f);
        FrameLayout root = new FrameLayout(this);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff101e2f, 0xff07131d}));

        FrameLayout canvas = new FrameLayout(this);
        root.addView(canvas, new FrameLayout.LayoutParams(dp(1280), dp(720), Gravity.CENTER));
        mHome = column();
        mSettings = column();
        mSettings.setVisibility(View.GONE);
        canvas.addView(new Waveform(this));
        canvas.addView(mHome);
        canvas.addView(mSettings);

        LinearLayout header = row();
        ImageView mic = new ImageView(this);
        mic.setImageResource(R.drawable.ic_voice_mic);
        header.addView(mic, dp(44), dp(44));
        header.addView(label("  " + getString(R.string.app_name), 24, WHITE));
        header.addView(label(versionLabel(), 17, SOFT), weighted());
        mStatusA11y = label("", 17, MINT);
        mStatusWalleve = label("", 17, MINT);
        header.addView(mStatusA11y);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(-2, -2);
        badgeLp.leftMargin = dp(12);
        header.addView(mStatusWalleve, badgeLp);
        FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(-1, dp(46));
        top.setMargins(dp(82), dp(50), dp(82), 0);
        canvas.addView(header, top);

        LinearLayout body = row();
        LinearLayout left = column();
        body.addView(left, dp(536), -1);

        // Settings buttons
        mBtnMode = makeActionButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int next = (Prefs.getHijackMode(MainActivity.this) + 1) % Prefs.MODE_COUNT;
                Prefs.setHijackMode(MainActivity.this, next);
                Prefs.appendLog(MainActivity.this, "切换模式 -> " + Prefs.getModeTitle(next));
                refreshUi();
            }
        });
        left.addView(mBtnMode, btnLp());

        mBtnStripPunct = makeActionButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean nv = !Prefs.isStripPunctuation(MainActivity.this);
                Prefs.setStripPunctuation(MainActivity.this, nv);
                refreshUi();
            }
        });

        mBtnReplaceMode = makeActionButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean nv = !Prefs.isReplaceMode(MainActivity.this);
                Prefs.setReplaceMode(MainActivity.this, nv);
                refreshUi();
            }
        });

        mBtnYoutubeDirect = makeActionButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean nv = !Prefs.isYoutubeDirectSearch(MainActivity.this);
                Prefs.setYoutubeDirectSearch(MainActivity.this, nv);
                refreshUi();
            }
        });
        left.addView(mBtnYoutubeDirect, btnLp());

        mBtnToast = makeActionButton("", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean nv = !Prefs.isShowToast(MainActivity.this);
                Prefs.setShowToast(MainActivity.this, nv);
                refreshUi();
            }
        });
        left.addView(mBtnToast, btnLp());

        // Utility row
        LinearLayout utilRow = new LinearLayout(this);
        utilRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnA11ySettings = makeActionButton("无障碍设置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "无法打开无障碍设置", Toast.LENGTH_SHORT).show();
                }
            }
        });
        Button btnImePicker = makeActionButton("切换输入法", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showInputMethodPicker();
            }
        });
        Button btnResync = makeActionButton("重同步语音引擎", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                WalleveController.ensureWalleveServiceStarted(MainActivity.this);
                Prefs.notifySync(MainActivity.this);
                Prefs.appendLog(MainActivity.this, "手动重同步 Walleve 劫持状态");
                Toast.makeText(MainActivity.this, "已重同步 Walleve 状态", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams u1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        u1.rightMargin = dp(8);
        LinearLayout.LayoutParams u2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        u2.rightMargin = dp(8);
        LinearLayout.LayoutParams u3 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        utilRow.addView(btnA11ySettings, u1);
        utilRow.addView(btnImePicker, u2);
        utilRow.addView(btnResync, u3);
        left.addView(utilRow, btnLp());

        for (int i = 0; i < utilRow.getChildCount(); i++) {
            View action = utilRow.getChildAt(i);
            action.getLayoutParams().height = LinearLayout.LayoutParams.MATCH_PARENT;
        }

        left.addView(makeActionButton("返回试写", v -> showSettings(false)), btnLp());
        left.addView(label("覆盖写入时，自绘键盘会先清空原内容。", 17, SOFT));
        left.addView(label("模式 C 支持语音指令，例如“观看 CCTV-5”。", 17, SOFT));
        mStatusContext = label("", 17, MINT);
        left.addView(mStatusContext, line(70, 10));

        mLogs = new ScrollView(this);
        mLogs.setFocusable(true);
        mLogs.setBackground(outline());
        mLogs.setPadding(dp(20), dp(16), dp(20), dp(16));
        mLogView = label("", 17, 0xffcbdde4);
        mLogView.setTypeface(Typeface.MONOSPACE);
        mLogView.setLineSpacing(dp(4), 1f);
        mLogs.addView(mLogView);
        body.addView(mLogs, spaced());

        mSettings.setPadding(dp(82), dp(132), dp(82), dp(60));
        LinearLayout titles = row();
        titles.addView(label("更多设置", 28, WHITE), dp(554), -1);
        titles.addView(label("实时识别与写入日志", 22, MINT));
        mSettings.addView(titles, line(48, 0));
        mSettings.addView(body, line(462, 14));

        buildHome(btnA11ySettings, btnResync);
        setContentView(root);
        if (VoiceHijackAccessibilityService.isRunning() && WalleveController.isWalleveEnabled(this)) {
            mTestInput.requestFocus();
        } else {
            mSetup.requestFocus();
        }
    }

    private void buildHome(Button accessibility, Button resync) {
        mHome.setPadding(dp(82), dp(149), dp(508), 0);
        mHome.addView(label("按住语音键，说出片名", 40, WHITE), line(62, 0));
        mHint = label("", 21, SOFT);
        mHome.addView(mHint, line(40, 4));
        mHome.addView(label("试说一句", 17, MINT), line(28, 34));

        mTestInput = new EditText(this);
        mTestInput.setId(View.generateViewId());
        mTestInput.setSingleLine(true);
        // An automatically opened TV keyboard would cover the controls on focus.
        mTestInput.setShowSoftInputOnFocus(false);
        mTestInput.setHint("例如，流浪地球");
        mTestInput.setHintTextColor(0xff8ba4b1);
        mTestInput.setTextColor(WHITE);
        mTestInput.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(25));
        mTestInput.setBackground(outline());
        mTestInput.setPadding(dp(23), 0, dp(23), 0);
        mHome.addView(mTestInput, line(82, 10));

        LinearLayout options = row();
        options.addView(mBtnReplaceMode, weighted());
        options.addView(mBtnStripPunct, spaced());
        mHome.addView(options, line(65, 20));

        LinearLayout actions = row();
        Button clear = makeActionButton("清空试写", v -> {
            mTestInput.setText("");
            mTestInput.requestFocus();
        });
        mSetup = makeActionButton("", v -> {
            if (VoiceHijackAccessibilityService.isRunning()) resync.performClick();
            else accessibility.performClick();
        });
        mMore = makeActionButton("设置与日志", v -> showSettings(true));
        actions.addView(clear, weighted());
        actions.addView(mSetup, spaced());
        actions.addView(mMore, spaced());
        mHome.addView(actions, line(65, 14));
        mModeSummary = label("", 17, SOFT);
        mHome.addView(mModeSummary, line(36, 35));

        // Single-line editors can consume D-pad down when the cursor is active.
        mTestInput.setOnKeyListener((v, key, event) -> {
            if (key != KeyEvent.KEYCODE_DPAD_DOWN) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) mBtnReplaceMode.requestFocus();
            return true;
        });
    }

    private void showSettings(boolean open) {
        mSettings.setVisibility(open ? View.VISIBLE : View.GONE);
        mHome.setVisibility(open ? View.GONE : View.VISIBLE);
        (open ? mBtnMode : mMore).requestFocus();
        if (open) showLatestLog();
    }

    @Override
    public void onBackPressed() {
        if (mSettings.isShown()) showSettings(false);
        else super.onBackPressed();
    }

    private void showLatestLog() {
        // Do not steal focus from the controls or jump while someone reads older entries.
        mLogs.post(() -> {
            if (!mLogs.hasFocus()) mLogs.scrollTo(0, mLogView.getBottom());
        });
    }

    private String inputStatus(int mode) {
        if (Prefs.isLastInInputContext()) return "框内打字";
        switch (mode) {
            case Prefs.MODE_C_VOICE_COMMANDS:
                return "框外语音指令";
            case Prefs.MODE_A_PLUS_CLIPBOARD:
                return "框外复制";
            case Prefs.MODE_B_NATIVE_FALLBACK:
                return "框外原厂语音";
            default:
                return "框外静默";
        }
    }

    private void refreshUi() {
        boolean a11yOk = VoiceHijackAccessibilityService.isRunning();
        boolean walleveOk = WalleveController.isWalleveEnabled(this);
        int mode = Prefs.getHijackMode(this);
        badge(mStatusA11y, a11yOk, a11yOk ? "无障碍已连接" : "无障碍未连接");
        badge(mStatusWalleve, walleveOk, walleveOk ? "语音引擎已启用" : "语音引擎不可用");
        mSetup.setText(a11yOk ? "重新同步" : "无障碍设置");
        if (!a11yOk) {
            mHint.setText("请在无障碍设置中开启“" + getString(R.string.a11y_service_label) + "”。");
        } else if (!walleveOk) {
            mHint.setText("请确认电视已启用 TCL 语音引擎，再按「重新同步」。");
        } else if (Prefs.isLastInInputContext()) {
            mHint.setText("已选中输入框，松开语音键后即可看到文字。");
        } else {
            mHint.setText("请先用方向键选中下方的试写框。");
        }

        String modeTitle = Prefs.getModeTitle(mode);
        mModeSummary.setText(modeTitle + (a11yOk ? "    ·    " + inputStatus(mode) : ""));
        mStatusContext.setText(a11yOk
                ? "当前焦点  " + Prefs.getLastContextLabel() + "  ·  " + inputStatus(mode)
                : "等待无障碍服务连接");
        mBtnMode.setText(modeTitle + "   ›");
        mBtnStripPunct.setText("句末标点   " + (Prefs.isStripPunctuation(this) ? "去掉" : "保留"));
        mBtnReplaceMode.setText("写入方式   " + (Prefs.isReplaceMode(this) ? "覆盖" : "追加"));
        mBtnYoutubeDirect.setText("YouTube TV 应用内语音直搜   " + (Prefs.isYoutubeDirectSearch(this) ? "开启" : "关闭"));
        mBtnToast.setText("识别结果气泡提示   " + (Prefs.isShowToast(this) ? "开启" : "关闭"));
        String logText = Prefs.getLogsText();
        if (!logText.contentEquals(mLogView.getText())) {
            mLogView.setText(logText);
            if (mSettings.isShown()) showLatestLog();
        }
    }

    private void badge(TextView view, boolean ready, String message) {
        String text = "●   " + message;
        if (text.contentEquals(view.getText())) return;
        view.setText(text);
        view.setTextColor(ready ? MINT : 0xffffcc92);
        view.setBackground(shape(ready ? 0xff163934 : 0xff493421, 0, 22));
        view.setPadding(dp(18), dp(9), dp(18), dp(9));
    }

    private GradientDrawable shape(int fill, int edge, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (edge != 0) d.setStroke(dp(2), edge);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private StateListDrawable outline() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, shape(0xff132f36, MINT, 16));
        states.addState(new int[]{}, shape(0xff112632, 0xff43606d, 16));
        return states;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(size));
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private Button makeActionButton(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setIncludeFontPadding(false);
        b.setTextColor(WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(20));
        b.setStateListAnimator(null);
        b.setBackground(shape(PANEL, 0, 15));
        b.setPadding(0, 0, 0, 0);
        b.setFocusable(true);
        b.setOnFocusChangeListener((v, focused) -> {
            b.setBackground(shape(focused ? MINT : PANEL, 0, 15));
            b.setTextColor(focused ? DARK : WHITE);
        });
        b.setOnClickListener(listener);
        return b;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams line(int height, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(height));
        lp.topMargin = dp(gap);
        return lp;
    }

    private LinearLayout.LayoutParams btnLp() {
        LinearLayout.LayoutParams lp = line(56, 0);
        lp.bottomMargin = dp(11);
        return lp;
    }

    private LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(0, -1, 1f);
    }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams lp = weighted();
        lp.leftMargin = dp(18);
        return lp;
    }

    private int dp(int value) {
        return Math.round(value * mScale);
    }

    /** Draw once at the design size. The ornament needs no timer or animation. */
    private static final class Waveform extends View {
        private static final int[] LEVELS = {
                8, 17, 24, 15, 35, 61, 34, 26, 52, 82, 46, 31, 55, 36, 13, 26, 20, 12, 6
        };
        private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RadialGradient glow = new RadialGradient(0, 0, 440,
                new int[]{0xff17534f, 0x8c103c44, 0x00172531}, null, Shader.TileMode.CLAMP);

        Waveform(Context context) {
            super(context);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float scale = Math.min(getWidth() / 1280f, getHeight() / 720f);
            canvas.translate(getWidth() / 2f + 365 * scale, getHeight() / 2f);
            canvas.scale(scale, scale);
            brush.setShader(glow);
            brush.setStyle(Paint.Style.FILL);
            brush.setAlpha(255);
            canvas.drawCircle(0, 0, 440, brush);
            brush.setShader(null);
            brush.setStyle(Paint.Style.STROKE);
            brush.setStrokeWidth(1.4f);
            for (int i = 0; i < 6; i++) {
                brush.setColor(Color.argb(57 - 9 * i, 128, 236, 204));
                canvas.drawCircle(0, 0, 115 + i * 28, brush);
            }
            brush.setStrokeWidth(7);
            brush.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < LEVELS.length; i++) {
                int offset = i - LEVELS.length / 2;
                brush.setColor(Color.argb(255 - Math.abs(offset) * 14, 135, 244, 207));
                canvas.drawLine(offset * 14, -LEVELS[i], offset * 14, LEVELS[i], brush);
            }
        }
    }
}
