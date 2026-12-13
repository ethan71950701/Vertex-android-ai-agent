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
    static final String ACTION_SHOW = "com.phoneai.overlay.wear.SHOW";   // 回覆到了：打開來看，不聽、不清紀錄
    static final String ASK = "/vertex/ask";
    private static final int REQ_SPEECH = 1, REQ_INPUT = 2, REQ_PERM = 3;
    private static final long ACK_TIMEOUT_MS = 20000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ScrollView scroll;
    private LinearLayout list;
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
        return Intent.ACTION_MAIN.equals(a) || Intent.ACTION_ASSIST.equals(a) || Intent.ACTION_VOICE_COMMAND.equals(a) || ACTION_LISTEN.equals(a);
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
        WatchListener.visible = false;
        try { unregisterReceiver(changed); } catch (Exception ignored) { }
        super.onPause();
    }

    // ---------- 畫面 ----------

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    // 配色：深色暖色底、米白字、一個暖橘色重點色（Vertex 自己的，不用別家的標誌或圖示）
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
        col.setPadding(side, (int) (w * 0.12f), side, (int) (w * 0.24f));

        TextView title = new TextView(this);
        title.setText("Vertex");
        title.setTextColor(TEXT);
        title.setTextSize(17);
        title.setTypeface(Typeface.create(Typeface.SERIF, Typeface.NORMAL));
        title.setGravity(Gravity.CENTER);
        col.addView(title);

        TextView sub = new TextView(this);
        sub.setText("想問什麼？");
        sub.setTextColor(MUTED);
        sub.setTextSize(11);
        sub.setGravity(Gravity.CENTER);
        col.addView(sub);

        // 圓形麥克風鈕
        android.widget.ImageView mic = new android.widget.ImageView(this);
        mic.setImageResource(R.drawable.ic_mic);
        mic.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(ACCENT);
        mic.setBackground(bg);
        mic.setContentDescription("講話");
        mic.setOnClickListener(v -> listen());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(52), dp(52));
        mlp.topMargin = dp(10);
        mlp.bottomMargin = dp(8);
        col.addView(mic, mlp);

        status = new TextView(this);
        status.setTextColor(MUTED);
        status.setTextSize(11);
        status.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.ITALIC));
        status.setGravity(Gravity.CENTER);
        status.setVisibility(View.GONE);
        status.setPadding(0, 0, 0, dp(4));
        col.addView(status);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        col.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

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
        clp.topMargin = dp(16);
        col.addView(clear, clp);

        scroll.addView(col);
        setContentView(scroll);
    }

    private void render(boolean toBottom) {
        list.removeAllViews();
        JSONArray a = Store.all(this);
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
            } else if ("ack".equals(k)) {
                // 手機的送出結果：小小的灰字
                tv.setText("📱 " + t);
                tv.setTextColor(MUTED);
                tv.setTextSize(10);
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
                lp.topMargin = dp(10);
                tv.setCompoundDrawablePadding(dp(6));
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

    private void setStatus(String s) {
        main.post(() -> {
            status.setText(s == null ? "" : s);
            status.setVisibility(s == null ? View.GONE : View.VISIBLE);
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
