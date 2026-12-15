package com.ai.phoneagent.automation;

import android.app.Activity;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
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
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            int seconds = 7 * 3600 + 30 * 60 + elapsedSeconds++;
            clock.setText(String.format(Locale.ROOT, "%02d:%02d:%02d",
                    seconds / 3600 % 24, seconds / 60 % 60, seconds % 60));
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

        // The coordinate-only driver test shares this activity and leaves the clock stopped.
        // In the driver tests this view emits real content updates while approval is pending.
        clock = new TextView(this);
        column.addView(clock);
        if (getIntent().getBooleanExtra("swipeFixture", false)) {
            addScrollFixture(column, getIntent().getBooleanExtra("gestureOnly", false));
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
        column.addView(control);
        for (int i = 0; i < 5; i++) {
            TextView row = new TextView(this);
            row.setText("Fixture row " + i);
            column.addView(row);
        }
        setContentView(column);
    }

    private void addScrollFixture(LinearLayout column, boolean gestureOnly) {
        TextView status = new TextView(this);
        status.setText("Scroll at top");
        column.addView(status);
        ScrollView list = new ScrollView(this) {
            private boolean touched;

            @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(info);
                if (gestureOnly) info.setScrollable(false);
            }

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
        clock.removeCallbacks(tick);
        super.onStop();
    }
}
