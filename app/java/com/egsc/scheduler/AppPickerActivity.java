package com.egsc.scheduler;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 应用选择器：搜索并挑选要单独指定模式的应用 */
public class AppPickerActivity extends Activity {

    private final List<Apps.Entry> all = new ArrayList<>();
    private final List<Apps.Entry> shown = new ArrayList<>();
    private final Set<String> exclude = new HashSet<>();
    private EditText search;
    private PickerAdapter adapter;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(Theme.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_app_picker);

        boolean forGame = getIntent() != null && getIntent().getBooleanExtra("for_game", false);
        boolean forRefresh = getIntent() != null && getIntent().getBooleanExtra("for_refresh", false);
        String customTitle = getIntent() == null ? null : getIntent().getStringExtra("picker_title");
        String customSub = getIntent() == null ? null : getIntent().getStringExtra("picker_sub");
        ArrayList<String> ex = getIntent() == null ? null : getIntent().getStringArrayListExtra("exclude");
        if (ex != null) exclude.addAll(ex);
        TextView title = (TextView) findViewById(R.id.picker_title);
        TextView sub = (TextView) findViewById(R.id.picker_sub);
        if (title != null) {
            title.setText(customTitle != null && !customTitle.isEmpty()
                    ? customTitle : (forGame ? "手动添加游戏" : "选择应用"));
        }
        if (sub != null) {
            String def = forGame ? "选择需要按游戏处理的应用"
                    : (forRefresh ? "为该应用固定刷新率" : "选中后为其指定调度模式");
            sub.setText(customSub != null && !customSub.isEmpty() ? customSub : def);
        }

        findViewById(R.id.picker_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        search = (EditText) findViewById(R.id.picker_search);
        ListView list = (ListView) findViewById(R.id.picker_list);
        adapter = new PickerAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= shown.size()) return;
                Intent data = new Intent();
                data.putExtra("pkg", shown.get(position).pkg);
                setResult(RESULT_OK, data);
                finish();
            }
        });

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                filter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Apps.Entry> loaded = Apps.load(AppPickerActivity.this);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        all.clear();
                        all.addAll(loaded);
                        filter();
                    }
                });
            }
        }).start();
    }

    private void filter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Apps.Entry e : all) {
            if (exclude.contains(e.pkg)) continue;
            if (q.isEmpty()
                    || e.label.toLowerCase(Locale.ROOT).contains(q)
                    || e.pkg.toLowerCase(Locale.ROOT).contains(q)) {
                shown.add(e);
                if (shown.size() >= 120) break;
            }
        }
        adapter.notifyDataSetChanged();
    }

    private class PickerAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = LayoutInflater.from(AppPickerActivity.this)
                        .inflate(R.layout.item_picker, parent, false);
            }
            Apps.Entry e = shown.get(position);
            ImageView icon = (ImageView) convertView.findViewById(R.id.picker_icon);
            TextView name = (TextView) convertView.findViewById(R.id.picker_name);
            TextView pkg = (TextView) convertView.findViewById(R.id.picker_pkg);
            if (e.icon != null) icon.setImageDrawable(e.icon);
            name.setText(e.label);
            pkg.setText(e.pkg);
            return convertView;
        }
    }
}
