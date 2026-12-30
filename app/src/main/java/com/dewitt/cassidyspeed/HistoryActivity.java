package com.dewitt.cassidyspeed;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Past test runs, newest first, grouped under day headers
 * (Today / Yesterday / explicit date).
 *
 * Layout (redesigned in v1.3): a fixed header, the scrolling list in
 * the middle, and a fixed FOOTER holding Clear History. In v1.1/v1.2
 * the button sat in the scrolling column below the list and was
 * pushed off the bottom of the screen on Chris's S25 Ultra —
 * unreachable. Pinned in the footer between the header and the list,
 * no control can be clipped at any font or display size: the list
 * takes whatever space is left and scrolls inside it.
 *
 * Each entry is a card: time + a type badge (FULL / DOWNLOAD /
 * UPLOAD), the big download and upload numbers in the user's chosen
 * unit with ping, and one small line with the network and location
 * stamps. Built programmatically, like the rest of the app.
 */
public class HistoryActivity extends Activity {

    private ListView listView;
    private TextView emptyView;
    private Button clearButton;
    private final List<Object> items = new ArrayList<>(); // String header | TestHistory.Entry
    private HistoryAdapter adapter;
    private float density;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        int pad = dp(24);
        int padSmall = dp(12);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        // ---- fixed header ----
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(pad, pad, pad, padSmall);
        TextView title = new TextView(this);
        title.setText("Test History");
        title.setTextSize(22);
        title.setTextColor(getColor(R.color.text_primary));
        header.addView(title);
        TextView sub = new TextView(this);
        sub.setText("Stored only on this phone. Nothing is uploaded.");
        sub.setTextSize(13);
        sub.setTextColor(getColor(R.color.text_secondary));
        header.addView(sub);
        root.addView(header);

        // ---- scrolling middle: the list, or the empty note ----
        FrameLayout middle = new FrameLayout(this);
        middle.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        middle.addView(listView);
        emptyView = new TextView(this);
        emptyView.setText("No tests yet \u2014 run one and it will show up here.");
        emptyView.setTextSize(15);
        emptyView.setTextColor(getColor(R.color.text_secondary));
        emptyView.setPadding(pad, pad, pad, pad);
        middle.addView(emptyView);
        root.addView(middle);

        // ---- fixed footer: Clear History always lives here ----
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setBackgroundColor(getColor(R.color.panel));
        footer.setPadding(pad, padSmall, pad, padSmall);
        clearButton = new Button(this);
        clearButton.setText("Clear History");
        clearButton.setOnClickListener(v -> {
            TestHistory.clear(this);
            refresh();
        });
        footer.addView(clearButton);
        root.addView(footer);

        setContentView(root);
        refresh();
    }

    private int dp(int v) {
        return (int) (v * density);
    }

    private void refresh() {
        List<TestHistory.Entry> entries = TestHistory.load(this);
        items.clear();
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);
        LocalDate current = null;
        for (TestHistory.Entry e : entries) { // already newest-first
            LocalDate day = Instant.ofEpochMilli(e.timeMs)
                    .atZone(ZoneId.systemDefault()).toLocalDate();
            if (!day.equals(current)) {
                current = day;
                items.add(day.equals(today) ? "Today"
                        : day.equals(yesterday) ? "Yesterday"
                        : new SimpleDateFormat("MMM d, yyyy", Locale.US)
                                .format(new Date(e.timeMs)));
            }
            items.add(e);
        }
        if (adapter == null) {
            adapter = new HistoryAdapter();
            listView.setAdapter(adapter);
        } else {
            adapter.notifyDataSetChanged();
        }
        boolean empty = entries.isEmpty();
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        clearButton.setEnabled(!empty);
    }

    private static String badgeFor(String type) {
        if ("Full test".equals(type)) return "FULL";
        if ("Download only".equals(type)) return "DOWNLOAD";
        if ("Upload only".equals(type)) return "UPLOAD";
        return type == null ? "TEST" : type.toUpperCase(Locale.US);
    }

    private class HistoryAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return items.get(position) instanceof String ? 0 : 1;
        }

        @Override
        public boolean isEnabled(int position) {
            return false; // headers and cards are display-only
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Object item = items.get(position);
            if (item instanceof String) {
                TextView header = new TextView(HistoryActivity.this);
                header.setText((String) item);
                header.setTextSize(16);
                header.setTypeface(null, android.graphics.Typeface.BOLD);
                header.setTextColor(getColor(R.color.text_primary));
                header.setPadding(dp(24), dp(18), dp(24), dp(4));
                return header;
            }
            return buildCard((TestHistory.Entry) item);
        }
    }

    private View buildCard(TestHistory.Entry e) {
        boolean bits = RateFormat.useBits(this);
        String unit = RateFormat.unitLabel(bits);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(16), dp(6), dp(16), dp(6));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(getColor(R.color.panel));
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        outer.addView(card);

        // Row 1: time, then the type badge.
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        TextView time = new TextView(this);
        time.setText(new SimpleDateFormat("h:mm a", Locale.US).format(new Date(e.timeMs)));
        time.setTextSize(15);
        time.setTypeface(null, android.graphics.Typeface.BOLD);
        time.setTextColor(getColor(R.color.text_primary));
        time.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row1.addView(time);
        TextView badge = new TextView(this);
        badge.setText(badgeFor(e.type));
        badge.setTextSize(12);
        badge.setTypeface(null, android.graphics.Typeface.BOLD);
        badge.setTextColor(getColor(R.color.accent));
        row1.addView(badge);
        card.addView(row1);

        // Row 2: the big numbers (phases that ran), then ping.
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(8), 0, 0);
        if (e.downBps >= 0) {
            row2.addView(bigNumber("\u2193 " + RateFormat.value(e.downBps, bits) + " " + unit,
                    getColor(R.color.accent)));
        }
        if (e.upBps >= 0) {
            row2.addView(bigNumber("\u2191 " + RateFormat.value(e.upBps, bits) + " " + unit,
                    getColor(R.color.text_primary)));
        }
        if (e.pingMs >= 0) {
            TextView ping = new TextView(this);
            ping.setText("Ping " + e.pingMs + " ms");
            ping.setTextSize(14);
            ping.setTextColor(getColor(R.color.text_secondary));
            row2.addView(ping);
        }
        card.addView(row2);

        // Row 3: one small line — download source · network · location.
        // The source leads (v1.6) so the ellipsize can never clip the
        // one fact this line must always show.
        List<String> meta = new ArrayList<>();
        if (e.source != null && !e.source.isEmpty()) meta.add("Download via " + e.source);
        if (e.network != null && !e.network.isEmpty()) meta.add(e.network);
        if (e.location != null && !e.location.isEmpty()) meta.add(e.location);
        if (!meta.isEmpty()) {
            TextView metaView = new TextView(this);
            metaView.setText(String.join(" \u00b7 ", meta));
            metaView.setTextSize(13);
            metaView.setTextColor(getColor(R.color.text_secondary));
            metaView.setPadding(0, dp(6), 0, 0);
            metaView.setSingleLine(true);
            metaView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            card.addView(metaView);
        }
        return outer;
    }

    private TextView bigNumber(String text, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(20);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setTextColor(color);
        tv.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return tv;
    }
}
