package com.ai.phoneagent.automation;

import android.app.Activity;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.ListView;
import android.widget.NumberPicker;
import android.view.Gravity;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;

/**
 * Lives in the test APK's own process. Only use framework classes here because the target
 * application's libraries (including Kotlin) are not on this process's classpath.
 */
public final class ChannelFixtureActivity extends Activity {
    private int clicks;
    private TextView clock;
    private int elapsedSeconds;
    private int offers;
    private final Runnable rotateOffer = new Runnable() {
        @Override public void run() {
            clock.setText("今日推荐 第 " + (++offers) + " 期");
            clock.postDelayed(this, 360);
        }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            int seconds = 7 * 3600 + 30 * 60 + elapsedSeconds++;
            if (getIntent().getBooleanExtra("rollingRecommendation", false)) {
                // Unlike passive clock ticks, these edits change the page's action identity.
                clock.setText(String.format(Locale.ROOT, "今日推荐 %05d", seconds));
            } else {
                clock.setText(String.format(Locale.ROOT, "%02d:%02d:%02d",
                        seconds / 3600 % 24, seconds / 60 % 60, seconds % 60));
            }
            clock.postDelayed(this, 300);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText("Fixture button");
        button.setOnClickListener(view -> button.setText("Received " + ++clicks));
        column.addView(button);

        if ("ariestest".equals(getIntent().getScheme())) {
            // Both aliases launch this activity. Verify the selected entry, not only the package.
            button.setText(getIntent().getComponent().getClassName());
            setContentView(column);
            return;
        }
        if (getIntent().getBooleanExtra("unpaidOrder", false)) {
            String[] steps = {"加入购物车", "去结算", "提交订单", "立即支付", "Unexpected payment"};
            button.setText(steps[0]);
            button.setOnClickListener(view -> button.setText(steps[++clicks]));
            TextView methods = new TextView(this);
            methods.setText("支付方式");
            column.addView(methods);
            setContentView(column);
            return;
        }
        // The coordinate-only driver test shares this activity and leaves the clock stopped.
        // In the driver tests this view emits real content updates while approval is pending.
        clock = new TextView(this);
        column.addView(clock);
        if (getIntent().getBooleanExtra("alarmListFixture", false)) {
            showAlarmList(column, null);
            setContentView(column);
            return;
        }
        if (getIntent().getBooleanExtra("alarmFixture", false)) {
            addAlarmFixture(column, button);
            setContentView(column);
            return;
        }
        if (getIntent().getBooleanExtra("positionFixture", false)) {
            LinearLayout pair = new LinearLayout(this);
            pair.addView(makeList("Left", false), new LinearLayout.LayoutParams(0, -1, 1));
            pair.addView(makeList("Right", getIntent().getBooleanExtra("pageOnly", false)),
                    new LinearLayout.LayoutParams(0, -1, 1));
            column.addView(pair, new LinearLayout.LayoutParams(-1, 0, 1));
            setContentView(column);
            return;
        }
        if (getIntent().getBooleanExtra("swipeFixture", false)) {
            addScrollFixture(column);
            setContentView(column);
            return;
        }
        Button control = new Button(this);
        control.setAllCaps(false);
        control.setText("Start clock");
        control.setOnClickListener(view -> {
            tick.run();
            control.setText("Replace target");
            control.setOnClickListener(ignored -> button.setText("Changed target"));
        });
        // Only the test harness starts this mock feed, before the first observation.
        control.setOnLongClickListener(view -> {
            column.removeAllViews();
            column.addView(clock);
            for (String text : new String[] {"首页", "外卖", "美食", "城南面包店", "白云小馆"}) {
                TextView title = new TextView(this);
                title.setText(text);
                column.addView(title);
            }
            button.setText("下单");
            column.addView(button);
            rotateOffer.run();
            return true;
        });
        column.addView(control);
        for (int i = 0; i < 5; i++) {
            TextView row = new TextView(this);
            row.setText("Fixture row " + i);
            column.addView(row);
        }
        setContentView(column);
    }

    private void showAlarmList(LinearLayout column, String saved) {
        column.removeAllViews();
        TextView name = new TextView(this);
        name.setText("闹钟");
        column.addView(name);
        Button add = new Button(this);
        add.setText("添加闹钟");
        column.addView(add);
        add.setOnClickListener(v -> {
            column.removeAllViews();
            Button title = new Button(this);
            column.addView(title);
            column.addView(clock);
            addAlarmFixture(column, title);
        });
        if (saved != null) {
            android.widget.Switch row = new android.widget.Switch(this);
            row.setText(saved + " 只响一次");
            row.setChecked(true);
            column.addView(row);
            TextView count = new TextView(this);
            count.setText("Saved x" + clicks);
            column.addView(count);
        }
    }

    // A real NumberPicker exposes virtual accessibility children. No system alarm is scheduled.
    private void addAlarmFixture(LinearLayout column, Button title) {
        title.setOnClickListener(null);
        title.setClickable(false);
        title.setText("添加闹钟");
        clock.setText("23小时58分钟后响铃");
        LinearLayout row = new LinearLayout(this);
        NumberPicker period = addWheel(row, "", 0, 1, 0);
        period.setDisplayedValues(new String[] { "上午", "下午" });
        NumberPicker hour = addWheel(row, "时", 1, 12, 8);
        boolean touchOnly = getIntent().getBooleanExtra("touchOnly", false);
        NumberPicker minute = touchOnly ? null : addWheel(row, "分", 0, 59, 48);
        if (touchOnly) {
            LinearLayout part = new LinearLayout(this);
            part.setOrientation(LinearLayout.VERTICAL);
            TextView label = new TextView(this);
            label.setText("分");
            label.setGravity(Gravity.CENTER);
            part.addView(label);
            part.addView(new MinuteWheelView());
            row.addView(part, new LinearLayout.LayoutParams(0, -2, 1));
        }
        column.addView(row);
        TextView repeat = new TextView(this);
        repeat.setText("只响一次");
        column.addView(repeat);
        Button save = new Button(this);
        save.setAllCaps(false);
        save.setText("确定");
        save.setOnClickListener(view -> {
            int h = hour.getValue() % 12 + period.getValue() * 12;
            if (getIntent().getBooleanExtra("alarmListFixture", false)) {
                clicks++;
                showAlarmList(column, String.format(Locale.ROOT, "%02d:%02d", h, minute.getValue()));
                return;
            }
            save.setText(String.format(Locale.ROOT, "Saved %02d:%02d x%d", h,
                    minute == null ? 0 : minute.getValue(), ++clicks));
        });
        column.addView(save);
    }

    /** A touch-only custom picker with five visible values and no accessibility scroll actions. */
    private final class MinuteWheelView extends LinearLayout {
        private int value = 48;
        private float down;
        @SuppressWarnings("deprecation")
        private final ResultReceiver changes = getIntent().getParcelableExtra("minuteChanges");
        MinuteWheelView() {
            super(ChannelFixtureActivity.this);
            setOrientation(VERTICAL);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            int pitch = getResources().getDisplayMetrics().heightPixels / 25;
            for (int i = 0; i < 5; i++) {
                TextView cell = new TextView(getContext());
                cell.setGravity(Gravity.CENTER);
                addView(cell, new LinearLayout.LayoutParams(-1, pitch));
            }
            update();
        }

        private void update() {
            for (int i = 0; i < 5; i++) {
                ((TextView) getChildAt(i)).setText(Integer.toString((value + 58 + i) % 60));
            }
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("example.MinuteWheelView");
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) down = event.getY();
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                float rows = (down - event.getY()) * 5 / getHeight();
                if (Math.abs(Math.abs(rows) - 1f) < 0.25f) {
                    value = (value + 60 + Math.round(rows)) % 60;
                    update();
                }
                // The fixture runs in a separate process. Report the view's own value, not a cached node.
                if (changes != null) changes.send(value, null);
            }
            return true;
        }
    }

    private NumberPicker addWheel(LinearLayout row, String heading, int min, int max, int value) {
        LinearLayout part = new LinearLayout(this);
        part.setOrientation(LinearLayout.VERTICAL);
        part.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView label = new TextView(this);
        label.setText(heading);
        part.addView(label);
        NumberPicker picker = new NumberPicker(this);
        picker.setMinValue(min);
        picker.setMaxValue(max);
        picker.setValue(value);
        picker.setWrapSelectorWheel(max > 1);
        part.addView(picker);
        row.addView(part, new LinearLayout.LayoutParams(0, -2, 1));
        return picker;
    }

    private ListView makeList(String name, boolean pageOnly) {
        ListView list = new ListView(this) {
            @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(info);
                if (pageOnly) info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION);
            }

            @Override public boolean performAccessibilityAction(int action, Bundle args) {
                if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.getId()) {
                    clock.setText(name + " position " + args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, -1));
                }
                return super.performAccessibilityAction(action, args);
            }
        };
        String[] items = new String[60];
        for (int i = 0; i < items.length; i++) items[i] = name + " " + (i + 1);
        list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, items));
        return list;
    }

    private void addScrollFixture(LinearLayout column) {
        TextView status = new TextView(this);
        status.setText("Scroll at top");
        column.addView(status);
        ScrollView list = new ScrollView(this) {
            private boolean touched;

            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) touched = true;
                return super.dispatchTouchEvent(event);
            }

            @Override protected void onScrollChanged(int x, int y, int oldX, int oldY) {
                super.onScrollChanged(x, y, oldX, oldY);
                if (y > 0 && oldY == 0) status.setText(touched ? "Moved by gesture" : "Moved by list");
            }
        };
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 60; i++) {
            TextView row = new TextView(this);
            row.setText("Item " + i);
            row.setMinHeight(getResources().getDisplayMetrics().heightPixels / 6);
            rows.addView(row);
        }
        list.addView(rows);
        column.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
    }

    @Override protected void onStop() {
        // The order and system resolver fixtures never construct a ticker.
        if (clock != null) {
            clock.removeCallbacks(tick);
            clock.removeCallbacks(rotateOffer);
        }
        super.onStop();
    }
}
