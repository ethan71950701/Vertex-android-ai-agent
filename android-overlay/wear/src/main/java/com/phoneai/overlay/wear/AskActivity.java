package com.phoneai.overlay.wear;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import android.app.RemoteInput;
import androidx.wear.input.RemoteInputIntentHelper;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 手錶主畫面：一打開（或長按 Home 鍵叫出）就開始聽你講話，講完把文字傳給手機的 Vertex（/vertex/ask），
 * 下面列出這幾則對話：你說的、手機的送出結果、Claude 的回覆。轉錶圈可以上下捲。
 */
public class AskActivity extends Activity {
    static final String ACTION_LISTEN = "com.phoneai.overlay.wear.LISTEN";
    static final String EXTRA_LISTEN = "listen";
    static final String ACTION_SHOW = "com.phoneai.overlay.wear.SHOW";   // 回覆到了：打開來看，不聽、不清紀錄
    static final String ASK = "/vertex/ask";
    private static final int REQ_SPEECH = 1, REQ_INPUT = 2, REQ_PERM = 3;
    private static final long ACK_TIMEOUT_MS = 20000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ScrollView scroll;
    private LinearLayout list;
    private TextView empty;
    private TextView status;
    private volatile long sentAt;

    private final BroadcastReceiver changed = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { render(true); }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // 回覆到了自動打開時，螢幕暗著也要亮起來顯示
        setTurnScreenOn(true);
        setShowWhenLocked(true);
        buildUi();
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM);
        if (saved == null && wantsListen(getIntent())) { Store.newSession(this); listen(); }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (wantsListen(intent)) { Store.newSession(this); listen(); }
    }

    private static boolean wantsListen(Intent i) {
        String a = i == null ? null : i.getAction();
        return Intent.ACTION_MAIN.equals(a) || Intent.ACTION_ASSIST.equals(a) || Intent.ACTION_VOICE_COMMAND.equals(a) || ACTION_LISTEN.equals(a)
                || (i != null && i.getBooleanExtra(EXTRA_LISTEN, false));   // 磚塊開的（磚塊只能帶 extra，不能設 action）
    }

    @Override
    protected void onResume() {
        super.onResume();
        WatchListener.visible = true;
        registerReceiver(changed, new IntentFilter(Store.CHANGED), Context.RECEIVER_NOT_EXPORTED);
        render(true);
        scroll.requestFocus();   // 錶圈捲動要有焦點
        // 已經在畫面上看到了：收掉「Claude 的回覆」通知
        android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
        if (nm != null) nm.cancel(1);
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(awakeCheck);
        WatchListener.visible = false;
        try { unregisterReceiver(changed); } catch (Exception ignored) { }
        super.onPause();
    }

    // ---------- 畫面 ----------

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    // 配色：深色暖色底、米白字、一個暖橘色重點色（腕語自己的，不用別家的標誌或圖示）
    static final int BG = 0xFF262624, SURFACE = 0xFF34332F, TEXT = 0xFFECE9E2, MUTED = 0xFF9C9A92, ACCENT = 0xFFC8794E;

    private void buildUi() {
        int w = getResources().getDisplayMetrics().widthPixels;
        int side = (int) (w * 0.11f);   // 圓形錶面：左右留邊，字才不會被切掉
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFocusable(true);
        scroll.setFocusableInTouchMode(true);
        scroll.setOnGenericMotionListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_SCROLL && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
                float delta = -ev.getAxisValue(MotionEvent.AXIS_SCROLL)
                        * ViewConfiguration.get(this).getScaledVerticalScrollFactor();
                scroll.smoothScrollBy(0, Math.round(delta));
                return true;
            }
            return false;
        });

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        // 底部多留空間：打字列和麥克風鈕固定浮在下面，最後一則才不會被它擋住
        col.setPadding(side, (int) (w * 0.12f), side, (int) (w * 0.36f));

        empty = new TextView(this);
        empty.setText("按麥克風說話\n或點左邊打字");
        empty.setTextColor(TEXT);
        empty.setTextSize(15);
        empty.setLineSpacing(0, 1.2f);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, (int) (w * 0.26f), 0, 0);
        col.addView(empty);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        col.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 正在聽、傳給手機中：放在對話最下面（最新的地方）
        status = new TextView(this);
        status.setTextColor(MUTED);
        status.setTextSize(11);
        status.setGravity(Gravity.CENTER);
        status.setVisibility(View.GONE);
        status.setPadding(0, dp(6), 0, 0);
        col.addView(status);

        TextView clear = new TextView(this);
        clear.setText("清除紀錄");
        clear.setTextColor(MUTED);
        clear.setTextSize(11);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(0x00000000);
        cbg.setStroke(dp(1), 0xFF4A4944);
        cbg.setCornerRadius(dp(14));
        clear.setBackground(cbg);
        clear.setOnClickListener(v -> Store.clear(this));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(20);
        col.addView(clear, clp);

        scroll.addView(col);

        // 底部固定一列：左邊「打字…」、右邊麥克風，捲到哪裡都按得到
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.setBackgroundColor(BG);
        root.addView(scroll);

        // 對話捲到底部時慢慢淡進底色，字才不會跟按鈕疊在一起
        View fade = new View(this);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{BG & 0x00FFFFFF, BG, BG}));
        root.addView(fade, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, (int) (w * 0.30f), Gravity.BOTTOM));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        TextView type = new TextView(this);
        type.setText("打字…");
        type.setTextColor(MUTED);
        type.setTextSize(13);
        type.setGravity(Gravity.CENTER_VERTICAL);
        type.setPadding(dp(14), 0, dp(14), 0);
        type.setSingleLine(true);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setColor(SURFACE);
        tbg.setCornerRadius(dp(22));
        type.setBackground(tbg);
        type.setContentDescription("打字");
        type.setOnClickListener(v -> typeInstead());
        bar.addView(type, new LinearLayout.LayoutParams((int) (w * 0.44f), dp(40)));

        android.widget.ImageView mic = new android.widget.ImageView(this);
        mic.setImageResource(R.drawable.ic_mic);
        mic.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(ACCENT);
        mic.setBackground(bg);
        mic.setContentDescription("講話");
        mic.setOnClickListener(v -> listen());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(44), dp(44));
        mlp.leftMargin = dp(6);
        bar.addView(mic, mlp);

        android.widget.FrameLayout.LayoutParams blp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        blp.bottomMargin = (int) (w * 0.10f);
        root.addView(bar, blp);
        setContentView(root);
    }

    /** 手機回報的送出結果分成幾種：送出中、送到了、要你自己按、失敗。失敗和要你按的才顯示文字。 */
    static final int ACK_PROGRESS = 0, ACK_OK = 1, ACK_INFO = 2, ACK_FAIL = 3;

    static int ackKind(String t) {
        if (t.matches("(?s).*(沒送出|沒成功|出錯|找不到|無法|失敗|沒有收到|沒有裝|沒開|不接受|看不出|截不到|Failed|failed|Could not|couldn't).*")) return ACK_FAIL;
        if (t.contains("按送出")) return ACK_INFO;
        if (t.contains("正在") || t.endsWith("…")) return ACK_PROGRESS;
        return ACK_OK;
    }

    private void render(boolean toBottom) {
        updateAwake();
        list.removeAllViews();
        JSONArray a = Store.all(this);
        boolean hasOld = Store.history(this).length() > 0;
        empty.setVisibility(a.length() == 0 && !hasOld ? View.VISIBLE : View.GONE);   // 有之前的對話就直接顯示它們
        renderHistory(a.length() > 0);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String k = o.optString("k"), t = o.optString("t");
            TextView tv = new TextView(this);
            tv.setLineSpacing(0, 1.15f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            if ("me".equals(k)) {
                // 你說的：靠右的圓角泡泡
                tv.setText(t);
                tv.setTextColor(TEXT);
                tv.setTextSize(13);
                GradientDrawable b = new GradientDrawable();
                b.setColor(SURFACE);
                b.setCornerRadius(dp(16));
                tv.setBackground(b);
                tv.setPadding(dp(12), dp(8), dp(12), dp(8));
                lp.gravity = Gravity.END;
                lp.leftMargin = dp(16);
                list.addView(tv, lp);
                // 泡泡下面一個小記號：送出中「…」、送到「✓」，等 Claude 回覆時顯示「思考中」
                String mark = markFor(a, i);
                if (mark != null) {
                    TextView m = new TextView(this);
                    m.setText(mark);
                    m.setTextColor(MUTED);
                    m.setTextSize(10);
                    LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    mp.gravity = Gravity.END;
                    mp.topMargin = dp(2);
                    mp.rightMargin = dp(6);
                    list.addView(m, mp);
                    if (mark.startsWith("✓")) list.addView(thinkingDots());   // Claude 還在想：三個跳動的小圓點
                }
                continue;
            } else if ("ack".equals(k)) {
                int kind = ackKind(t);
                if (kind == ACK_PROGRESS || kind == ACK_OK) continue;   // 正常的狀態只用泡泡下的小記號表示
                // 失敗或要你自己按：才顯示文字
                tv.setText((kind == ACK_FAIL ? "⚠ " : "ⓘ ") + t);
                tv.setTextColor(kind == ACK_FAIL ? 0xFFE8A08A : MUTED);
                tv.setTextSize(11);
                lp.width = LinearLayout.LayoutParams.MATCH_PARENT;
                tv.setGravity(Gravity.CENTER);
                lp.topMargin = dp(4);
            } else {
                // Claude 的回覆：不加泡泡，靠左的襯線字
                tv.setText(t);
                tv.setTextColor(TEXT);
                tv.setTextSize(14);
                tv.setTypeface(Typeface.create(Typeface.SERIF, Typeface.NORMAL));
                lp.width = LinearLayout.LayoutParams.MATCH_PARENT;
                View dot = new View(this);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(ACCENT);
                dot.setBackground(d);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(8), dp(8));
                dlp.topMargin = dp(12);
                list.addView(dot, dlp);
                lp.topMargin = dp(4);
            }
            list.addView(tv, lp);
        }
        JSONObject last = a.length() == 0 ? null : a.optJSONObject(a.length() - 1);
        if (last != null && !"me".equals(last.optString("k"))) setStatus(null);   // 手機回報了，或 Claude 回了
        if (toBottom) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    /** 之前的對話：放在這次的上面、顏色淡一點；畫面停在最下面，往上滑才看得到。 */
    private void renderHistory(boolean hasNow) {
        JSONArray h = Store.history(this);
        if (h.length() == 0) return;
        list.addView(divider("之前的對話"));
        java.text.SimpleDateFormat day = new java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.US);
        long lastAt = 0;
        for (int i = 0; i < h.length(); i++) {
            JSONObject o = h.optJSONObject(i);
            if (o == null) continue;
            long at = o.optLong("at");
            boolean me = "me".equals(o.optString("k"));
            if (me && at - lastAt > 30 * 60 * 1000L) {   // 隔了半小時以上：標一下時間
                TextView when = new TextView(this);
                when.setText(day.format(new java.util.Date(at)));
                when.setTextColor(MUTED);
                when.setTextSize(10);
                when.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                wp.topMargin = dp(10);
                list.addView(when, wp);
            }
            lastAt = at;
            TextView tv = new TextView(this);
            tv.setText(o.optString("t"));
            tv.setLineSpacing(0, 1.15f);
            tv.setAlpha(0.6f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            if (me) {
                tv.setTextColor(TEXT);
                tv.setTextSize(12);
                GradientDrawable b = new GradientDrawable();
                b.setColor(SURFACE);
                b.setCornerRadius(dp(14));
                tv.setBackground(b);
                tv.setPadding(dp(10), dp(6), dp(10), dp(6));
                lp.gravity = Gravity.END;
                lp.leftMargin = dp(16);
            } else {
                tv.setTextColor(TEXT);
                tv.setTextSize(13);
                tv.setTypeface(Typeface.create(Typeface.SERIF, Typeface.NORMAL));
                lp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            }
            list.addView(tv, lp);
        }
        if (hasNow) list.addView(divider("這次"));
    }

    private View divider(String label) {
        TextView d = new TextView(this);
        d.setText("— " + label + " —");
        d.setTextColor(MUTED);
        d.setTextSize(10);
        d.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(2);
        d.setLayoutParams(lp);
        return d;
    }

    /** 等 Claude 回覆時顯示的三個小圓點，輪流亮起來。 */
    private View thinkingDots() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);
        for (int i = 0; i < 3; i++) {
            View d = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(ACCENT);
            d.setBackground(g);
            d.setAlpha(0.3f);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(6), dp(6));
            p.rightMargin = dp(5);
            row.addView(d, p);
            android.animation.ObjectAnimator an = android.animation.ObjectAnimator.ofFloat(d, "alpha", 0.3f, 1f);
            an.setDuration(450);
            an.setStartDelay(i * 150L);
            an.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            an.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            an.start();
        }
        return row;
    }

    /** 第 i 則（你說的）下面要顯示的小記號；Claude 已經回了就不顯示。 */
    private static String markFor(JSONArray a, int i) {
        int state = -1;
        for (int j = i + 1; j < a.length(); j++) {
            JSONObject o = a.optJSONObject(j);
            if (o == null) continue;
            String k = o.optString("k");
            if ("me".equals(k) || "claude".equals(k)) return null;   // 已經回了，或你又講了下一句
            if ("ack".equals(k)) state = ackKind(o.optString("t"));
        }
        if (state == ACK_PROGRESS) return "送出中…";
        if (state == ACK_OK) return "✓ 已送出";
        return null;   // 還沒回報（狀態列會顯示），或失敗／要你按（下面有文字）
    }

    private void setStatus(String s) {
        main.post(() -> {
            status.setText(s == null ? "" : s);
            status.setVisibility(s == null ? View.GONE : View.VISIBLE);
            if (s != null) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    // ---------- 聽你講話 ----------

    private void listen() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "想跟 Claude 說什麼？");
        try {
            startActivityForResult(i, REQ_SPEECH);
        } catch (ActivityNotFoundException e) {
            typeInstead();
        }
    }

    /** 手錶沒有語音辨識：改開系統的輸入畫面（可以選語音或鍵盤）。 */
    private void typeInstead() {
        try {
            RemoteInput ri = new RemoteInput.Builder("text").setLabel("想跟 Claude 說什麼？").build();
            Intent i = RemoteInputIntentHelper.createActionRemoteInputIntent();
            RemoteInputIntentHelper.putRemoteInputsExtra(i, Collections.singletonList(ri));
            startActivityForResult(i, REQ_INPUT);
        } catch (Exception e) {
            setStatus("這支手錶沒有語音或文字輸入可以用");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) {
            if (req == REQ_SPEECH && res != RESULT_CANCELED) typeInstead();   // 語音辨識壞掉（不是你按取消）：改用輸入畫面
            return;
        }
        String text = null;
        if (req == REQ_SPEECH) {
            ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (r != null && !r.isEmpty()) text = r.get(0);
        } else if (req == REQ_INPUT) {
            Bundle b = RemoteInput.getResultsFromIntent(data);
            CharSequence cs = b == null ? null : b.getCharSequence("text");
            if (cs != null) text = cs.toString();
        }
        if (text != null && !text.trim().isEmpty()) send(text.trim());
    }

    // ---------- 螢幕保持亮著 ----------

    static final long WAIT_ON_MS = 60_000;   // 送出後等回覆：最多亮 60 秒（回覆掉了也不會一直耗電）
    static final long READ_ON_MS = 15_000;   // 回覆到了：再亮 15 秒讓你讀完
    private final Runnable awakeCheck = this::updateAwake;

    /** 等回覆時、回覆剛到時讓螢幕保持亮著；其他時候照手錶自己的設定暗掉。 */
    private void updateAwake() {
        main.removeCallbacks(awakeCheck);
        long until = awakeUntil(Store.all(this), System.currentTimeMillis());
        long now = System.currentTimeMillis();
        if (until > now) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            main.postDelayed(awakeCheck, until - now + 200);
        } else {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    /** 螢幕要亮到什麼時候（0 = 不用）：最後一句還沒回覆就亮到說完後 60 秒；最後是回覆就亮到回覆後 15 秒。 */
    static long awakeUntil(JSONArray a, long now) {
        long lastMe = 0, lastClaude = 0;
        boolean answered = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String k = o.optString("k");
            if ("me".equals(k)) { lastMe = o.optLong("at"); answered = false; }
            else if ("claude".equals(k)) { lastClaude = o.optLong("at"); answered = true; }
        }
        if (lastMe > 0 && !answered) return lastMe + WAIT_ON_MS;
        if (lastClaude > 0) return lastClaude + READ_ON_MS;
        return 0;
    }

    // ---------- 傳給手機 ----------

    private void send(final String text) {
        Store.add(this, "me", text);
        setStatus("傳給手機中…");
        final Context app = getApplicationContext();
        new Thread(() -> {
            try {
                List<Node> nodes = Tasks.await(Wearable.getNodeClient(app).getConnectedNodes(), 10, TimeUnit.SECONDS);
                if (nodes.isEmpty()) {
                    setStatus(null);
                    Store.add(app, "ack", "連不到手機：確認手機藍牙有開、Galaxy Wearable 有連上手錶。");
                    return;
                }
                Node target = nodes.get(0);
                for (Node n : nodes) if (n.isNearby()) { target = n; break; }
                sentAt = System.currentTimeMillis();
                Tasks.await(Wearable.getMessageClient(app).sendMessage(target.getId(), ASK, text.getBytes(StandardCharsets.UTF_8)), 10, TimeUnit.SECONDS);
                setStatus("手機處理中…");
                final long mine = sentAt;
                main.postDelayed(() -> checkAck(mine), ACK_TIMEOUT_MS);
            } catch (Exception e) {
                setStatus(null);
                Store.add(app, "ack", "傳不到手機：" + e.getMessage());
            }
        }).start();
    }

    /** 送出後 20 秒手機都沒回報：多半是手機上的 Vertex 還沒更新到有「手錶傳話」的版本。 */
    private void checkAck(long mine) {
        JSONArray a = Store.all(this);
        for (int i = a.length() - 1; i >= 0; i--) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && !"me".equals(o.optString("k")) && o.optLong("at") >= mine) { setStatus(null); return; }
        }
        setStatus(null);
        Store.add(this, "ack", "手機沒有回應：確認手機上的 Vertex 是有「手錶傳話」的新版本。");
    }
}
