package com.ai.phoneagent.automation;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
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

    @Override protected void onStop() {
        clock.removeCallbacks(tick);
        super.onStop();
    }
}
