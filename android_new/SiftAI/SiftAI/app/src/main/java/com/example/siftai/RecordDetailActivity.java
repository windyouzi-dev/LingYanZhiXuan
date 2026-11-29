package com.example.siftai;

import android.graphics.Color;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.GestureDetectorCompat;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 按月份查看原始识别记录，并支持多选删除。
 * 页面只读取本地历史库，不修改 MQTT 接收、解析与分发链路。
 */
public class RecordDetailActivity extends AppCompatActivity implements HistoryRepository.Listener {

    private static final int TYPE_DAY = 0;
    private static final int TYPE_RECORD = 1;
    private static final int FLING_MIN_DISTANCE = 120;
    private static final int FLING_MIN_VELOCITY = 200;

    private final Calendar selectedMonth = Calendar.getInstance();
    private final List<HistoryRepository.RecordEntry> currentRecords = new ArrayList<>();
    private final Set<Long> selectedIds = new HashSet<>();
    private final List<HistoryRepository.MonthOption> monthOptions = new ArrayList<>();

    private TextView tvMonthLabel;
    private TextView tvMonthTotal;
    private TextView tvMonthPass;
    private TextView tvMonthFail;
    private TextView tvMonthRate;
    private TextView tvManageRecords;
    private TextView tvSelectAllRecords;
    private TextView tvDeleteSelected;
    private TextView tvRecordsEmpty;
    private TextView btnPreviousMonth;
    private TextView btnNextMonth;
    private View layoutRecordActions;
    private ListView listRecords;

    private RecordAdapter adapter;
    private GestureDetectorCompat gestureDetector;
    private boolean selectionMode;
    private boolean mutationRunning;
    private int monthRequestVersion;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_record_detail);

        selectedMonth.set(Calendar.DAY_OF_MONTH, 1);
        selectedMonth.set(Calendar.HOUR_OF_DAY, 0);
        selectedMonth.set(Calendar.MINUTE, 0);
        selectedMonth.set(Calendar.SECOND, 0);
        selectedMonth.set(Calendar.MILLISECOND, 0);

        initViews();
        setupClicks();
        initGesture();
    }

    @Override
    protected void onStart() {
        super.onStart();
        HistoryRepository.getInstance(this).addListener(this);
        loadCurrentMonth();
        refreshMonthOptions(false);
    }

    @Override
    protected void onStop() {
        HistoryRepository.getInstance(this).removeListener(this);
        super.onStop();
    }

    @Override
    public void onHistoryChanged() {
        if (mutationRunning) return;
        loadCurrentMonth();
        refreshMonthOptions(true);
    }

    private void initViews() {
        tvMonthLabel = findViewById(R.id.tv_month_label);
        tvMonthTotal = findViewById(R.id.tv_month_total);
        tvMonthPass = findViewById(R.id.tv_month_pass);
        tvMonthFail = findViewById(R.id.tv_month_fail);
        tvMonthRate = findViewById(R.id.tv_month_rate);
        tvManageRecords = findViewById(R.id.tv_manage_records);
        tvSelectAllRecords = findViewById(R.id.tv_select_all_records);
        tvDeleteSelected = findViewById(R.id.tv_delete_selected);
        tvRecordsEmpty = findViewById(R.id.tv_records_empty);
        btnPreviousMonth = findViewById(R.id.btn_previous_month);
        btnNextMonth = findViewById(R.id.btn_next_month);
        layoutRecordActions = findViewById(R.id.layout_record_actions);
        listRecords = findViewById(R.id.list_records);

        adapter = new RecordAdapter();
        listRecords.setAdapter(adapter);
        listRecords.setEmptyView(tvRecordsEmpty);
    }

    private void setupClicks() {
        findViewById(R.id.btn_record_back).setOnClickListener(v -> finish());
        btnPreviousMonth.setOnClickListener(v -> changeMonth(-1));
        btnNextMonth.setOnClickListener(v -> changeMonth(1));
        tvMonthLabel.setOnClickListener(v -> showMonthPicker());
        tvManageRecords.setOnClickListener(v -> toggleSelectionMode());
        tvSelectAllRecords.setOnClickListener(v -> toggleSelectAll());
        tvDeleteSelected.setOnClickListener(v -> confirmDeleteSelected());
    }

    private void loadCurrentMonth() {
        final int requestVersion = ++monthRequestVersion;
        updateMonthHeader();
        tvRecordsEmpty.setText("正在读取本机历史记录...");

        HistoryRepository.getInstance(this).loadMonth(selectedMonth,
                new HistoryRepository.MonthCallback() {
                    @Override
                    public void onSuccess(HistoryRepository.MonthReport report) {
                        if (requestVersion != monthRequestVersion || isFinishing()) return;
                        renderMonth(report);
                    }

                    @Override
                    public void onError(Exception error) {
                        if (requestVersion != monthRequestVersion || isFinishing()) return;
                        tvRecordsEmpty.setText("读取失败，请稍后重试");
                        Toast.makeText(RecordDetailActivity.this,
                                "读取历史记录失败", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    private void renderMonth(HistoryRepository.MonthReport report) {
        currentRecords.clear();
        currentRecords.addAll(report.records);
        selectedIds.clear();
        exitSelectionMode();

        HistoryRepository.Summary summary = report.summary;
        tvMonthTotal.setText(String.valueOf(summary.total));
        tvMonthPass.setText(String.valueOf(summary.pass));
        tvMonthFail.setText(String.valueOf(summary.fail));
        tvMonthRate.setText(String.format(Locale.CHINA, "%.1f%%", summary.passRate));
        tvRecordsEmpty.setText("本月暂无识别记录\n可使用左右箭头切换月份");

        tvManageRecords.setEnabled(summary.total > 0 && !mutationRunning);
        tvManageRecords.setAlpha(summary.total > 0 && !mutationRunning ? 1f : 0.35f);

        adapter.setRows(buildDisplayRows(report.records));
        updateMonthButtons();
    }

    private List<DisplayRow> buildDisplayRows(List<HistoryRepository.RecordEntry> records) {
        Map<String, int[]> daySummary = new LinkedHashMap<>();
        for (HistoryRepository.RecordEntry record : records) {
            int[] values = daySummary.get(record.day);
            if (values == null) {
                values = new int[]{0, 0, 0};
                daySummary.put(record.day, values);
            }
            values[0]++;
            if (record.passed) values[1]++;
            else values[2]++;
        }

        List<DisplayRow> rows = new ArrayList<>(records.size() + daySummary.size());
        String lastDay = null;
        for (HistoryRepository.RecordEntry record : records) {
            if (!record.day.equals(lastDay)) {
                int[] values = daySummary.get(record.day);
                rows.add(DisplayRow.header(record.day, values[0], values[1], values[2]));
                lastDay = record.day;
            }
            rows.add(DisplayRow.record(record));
        }
        return rows;
    }

    private void updateMonthHeader() {
        tvMonthLabel.setText(String.format(Locale.CHINA, "%d年%d月  ▾",
                selectedMonth.get(Calendar.YEAR), selectedMonth.get(Calendar.MONTH) + 1));
        updateMonthButtons();
    }

    private void updateMonthButtons() {
        boolean canGoNext = canOpenNextMonth(selectedMonth);
        btnNextMonth.setEnabled(canGoNext && !mutationRunning);
        btnNextMonth.setAlpha(canGoNext && !mutationRunning ? 1f : 0.28f);
        btnPreviousMonth.setEnabled(!mutationRunning);
        btnPreviousMonth.setAlpha(mutationRunning ? 0.28f : 1f);
    }

    private boolean canOpenNextMonth(Calendar month) {
        Calendar now = Calendar.getInstance();
        int selectedKey = month.get(Calendar.YEAR) * 12 + month.get(Calendar.MONTH);
        int currentKey = now.get(Calendar.YEAR) * 12 + now.get(Calendar.MONTH);
        return selectedKey < currentKey;
    }

    private void changeMonth(int offset) {
        if (mutationRunning) return;
        if (offset > 0 && !canOpenNextMonth(selectedMonth)) return;
        exitSelectionMode();
        selectedMonth.add(Calendar.MONTH, offset);
        loadCurrentMonth();
    }

    private void showMonthPicker() {
        if (mutationRunning) return;
        if (monthOptions.isEmpty()) {
            Toast.makeText(this, "暂无可选择的月份", Toast.LENGTH_SHORT).show();
            refreshMonthOptions(false);
            return;
        }

        String[] labels = new String[monthOptions.size()];
        for (int i = 0; i < monthOptions.size(); i++) {
            HistoryRepository.MonthOption option = monthOptions.get(i);
            labels[i] = formatMonthOption(option);
        }

        new AlertDialog.Builder(this)
                .setTitle("选择月份")
                .setItems(labels, (dialog, which) -> {
                    Calendar target = parseMonthKey(monthOptions.get(which).key);
                    if (target == null) return;
                    exitSelectionMode();
                    selectedMonth.setTimeInMillis(target.getTimeInMillis());
                    loadCurrentMonth();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String formatMonthOption(HistoryRepository.MonthOption option) {
        Calendar month = parseMonthKey(option.key);
        if (month == null) return option.key;
        return String.format(Locale.CHINA, "%d年%d月 · 共 %d 件",
                month.get(Calendar.YEAR), month.get(Calendar.MONTH) + 1, option.total);
    }

    private Calendar parseMonthKey(String key) {
        if (key == null) return null;
        String[] parts = key.split("-");
        if (parts.length != 2) return null;
        try {
            Calendar month = Calendar.getInstance();
            month.clear();
            month.set(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]) - 1, 1);
            return month;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private String currentMonthKey() {
        return String.format(Locale.US, "%04d-%02d",
                selectedMonth.get(Calendar.YEAR), selectedMonth.get(Calendar.MONTH) + 1);
    }

    private void refreshMonthOptions(boolean recoverWhenMonthDisappears) {
        final String requestedMonth = currentMonthKey();
        HistoryRepository.getInstance(this).loadAvailableMonths(
                new HistoryRepository.MonthOptionsCallback() {
                    @Override
                    public void onSuccess(List<HistoryRepository.MonthOption> options) {
                        if (isFinishing()) return;
                        monthOptions.clear();
                        monthOptions.addAll(options);
                        if (!recoverWhenMonthDisappears
                                || requestedMonth.equals(currentMonthKey())) return;
                        if (!containsMonth(monthOptions, requestedMonth) && !monthOptions.isEmpty()) {
                            Calendar newest = parseMonthKey(monthOptions.get(0).key);
                            if (newest != null) {
                                selectedMonth.setTimeInMillis(newest.getTimeInMillis());
                                loadCurrentMonth();
                            }
                        }
                    }

                    @Override
                    public void onError(Exception error) {
                        // 月份选择失败不影响当前明细列表。
                    }
                });
    }

    private boolean containsMonth(List<HistoryRepository.MonthOption> options, String key) {
        for (HistoryRepository.MonthOption option : options) {
            if (option.key.equals(key)) return true;
        }
        return false;
    }

    private void toggleSelectionMode() {
        if (mutationRunning) return;
        if (currentRecords.isEmpty()) {
            Toast.makeText(this, "本月没有可管理的记录", Toast.LENGTH_SHORT).show();
            return;
        }
        if (selectionMode) exitSelectionMode();
        else {
            selectionMode = true;
            selectedIds.clear();
            updateSelectionUi();
            adapter.notifyDataSetChanged();
        }
    }

    private void exitSelectionMode() {
        selectionMode = false;
        selectedIds.clear();
        updateSelectionUi();
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void updateSelectionUi() {
        layoutRecordActions.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        tvManageRecords.setText(selectionMode ? "完成" : "管理");
        tvManageRecords.setEnabled(!mutationRunning && !currentRecords.isEmpty());
        tvManageRecords.setAlpha(!mutationRunning && !currentRecords.isEmpty() ? 1f : 0.35f);

        boolean allSelected = !currentRecords.isEmpty() && selectedIds.size() == currentRecords.size();
        tvSelectAllRecords.setText(allSelected ? "取消全选" : "全选");
        tvDeleteSelected.setText(String.format(Locale.CHINA, "删除 (%d)", selectedIds.size()));
        boolean canDelete = selectionMode && !selectedIds.isEmpty() && !mutationRunning;
        tvDeleteSelected.setEnabled(canDelete);
        tvDeleteSelected.setAlpha(canDelete ? 1f : 0.4f);
        tvSelectAllRecords.setEnabled(!mutationRunning);
    }

    private void toggleSelectAll() {
        if (!selectionMode || mutationRunning) return;
        if (selectedIds.size() == currentRecords.size()) selectedIds.clear();
        else {
            for (HistoryRepository.RecordEntry record : currentRecords) {
                selectedIds.add(record.id);
            }
        }
        updateSelectionUi();
        adapter.notifyDataSetChanged();
    }

    private void setRecordSelected(long id, boolean selected) {
        if (selected) selectedIds.add(id);
        else selectedIds.remove(id);
        updateSelectionUi();
        adapter.notifyDataSetChanged();
    }

    private void confirmDeleteSelected() {
        if (selectedIds.isEmpty() || mutationRunning) return;
        int count = selectedIds.size();
        new AlertDialog.Builder(this)
                .setTitle("删除识别记录")
                .setMessage("将从本机历史库删除选定的 " + count +
                        " 条记录，并同步重算趋势统计。此操作不可撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> deleteSelectedRecords())
                .show();
    }

    private void deleteSelectedRecords() {
        if (selectedIds.isEmpty() || mutationRunning) return;
        mutationRunning = true;
        updateSelectionUi();
        updateMonthButtons();
        tvDeleteSelected.setText("删除中...");

        HistoryRepository.getInstance(this).deleteRecords(new ArrayList<>(selectedIds),
                new HistoryRepository.MutationCallback() {
                    @Override
                    public void onSuccess(int affectedCount) {
                        if (isFinishing()) return;
                        mutationRunning = false;
                        exitSelectionMode();
                        Toast.makeText(RecordDetailActivity.this,
                                "已删除 " + affectedCount + " 条记录", Toast.LENGTH_SHORT).show();
                        loadCurrentMonth();
                        refreshMonthOptions(true);
                    }

                    @Override
                    public void onError(Exception error) {
                        if (isFinishing()) return;
                        mutationRunning = false;
                        updateSelectionUi();
                        updateMonthButtons();
                        Toast.makeText(RecordDetailActivity.this,
                                "删除失败，请稍后重试", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    private String dayLabel(String day) {
        try {
            Date date = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day);
            if (date == null) return day;
            return new SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(date);
        } catch (Exception ignored) {
            return day;
        }
    }

    @Override
    public void onBackPressed() {
        if (selectionMode && !mutationRunning) {
            exitSelectionMode();
            return;
        }
        super.onBackPressed();
    }

    private void initGesture() {
        gestureDetector = new GestureDetectorCompat(this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onFling(MotionEvent e1, MotionEvent e2,
                                           float velocityX, float velocityY) {
                        if (e1 == null || e2 == null) return false;
                        if (e2.getX() - e1.getX() > FLING_MIN_DISTANCE
                                && Math.abs(velocityX) > FLING_MIN_VELOCITY
                                && !selectionMode && !mutationRunning) {
                            finish();
                            overridePendingTransition(android.R.anim.slide_in_left,
                                    android.R.anim.slide_out_right);
                            return true;
                        }
                        return false;
                    }
                });
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return gestureDetector.onTouchEvent(event);
    }

    private static final class DisplayRow {
        static final int HEADER = 0;
        static final int ENTRY = 1;

        final int type;
        final String day;
        final int total;
        final int pass;
        final int fail;
        final HistoryRepository.RecordEntry record;

        private DisplayRow(int type, String day, int total, int pass, int fail,
                           HistoryRepository.RecordEntry record) {
            this.type = type;
            this.day = day;
            this.total = total;
            this.pass = pass;
            this.fail = fail;
            this.record = record;
        }

        static DisplayRow header(String day, int total, int pass, int fail) {
            return new DisplayRow(HEADER, day, total, pass, fail, null);
        }

        static DisplayRow record(HistoryRepository.RecordEntry record) {
            return new DisplayRow(ENTRY, null, 0, 0, 0, record);
        }
    }

    private final class RecordAdapter extends BaseAdapter {

        private final LayoutInflater inflater = LayoutInflater.from(RecordDetailActivity.this);
        private final SimpleDateFormat timeFormatter =
                new SimpleDateFormat("HH:mm:ss", Locale.CHINA);
        private List<DisplayRow> rows = new ArrayList<>();

        void setRows(List<DisplayRow> rows) {
            this.rows = rows;
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public DisplayRow getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            DisplayRow row = getItem(position);
            return row.record == null ? -position : row.record.id;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return getItem(position).type == DisplayRow.HEADER ? TYPE_DAY : TYPE_RECORD;
        }

        @Override
        public boolean isEnabled(int position) {
            return getItemViewType(position) == TYPE_RECORD;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            DisplayRow row = getItem(position);
            if (row.type == DisplayRow.HEADER) {
                return getHeaderView(row, convertView, parent);
            }
            return getRecordView(row, convertView, parent);
        }

        private View getHeaderView(DisplayRow row, View convertView, ViewGroup parent) {
            HeaderHolder holder;
            if (convertView == null) {
                convertView = inflater.inflate(R.layout.item_record_day, parent, false);
                holder = new HeaderHolder();
                holder.tvDay = convertView.findViewById(R.id.tv_record_day);
                holder.tvSummary = convertView.findViewById(R.id.tv_record_day_summary);
                convertView.setTag(holder);
            } else {
                holder = (HeaderHolder) convertView.getTag();
            }
            holder.tvDay.setText(dayLabel(row.day));
            holder.tvSummary.setText(String.format(Locale.CHINA,
                    "%d 件 · 合格 %d · 不合格 %d", row.total, row.pass, row.fail));
            return convertView;
        }

        private View getRecordView(DisplayRow row, View convertView, ViewGroup parent) {
            RecordHolder holder;
            if (convertView == null) {
                convertView = inflater.inflate(R.layout.item_record_entry, parent, false);
                holder = new RecordHolder();
                holder.container = convertView.findViewById(R.id.record_row_container);
                holder.checkBox = convertView.findViewById(R.id.cb_record);
                holder.tvLabel = convertView.findViewById(R.id.tv_record_label);
                holder.tvMeta = convertView.findViewById(R.id.tv_record_meta);
                holder.tvVerdict = convertView.findViewById(R.id.tv_record_verdict);
                convertView.setTag(holder);
            } else {
                holder = (RecordHolder) convertView.getTag();
            }

            HistoryRepository.RecordEntry record = row.record;
            holder.tvLabel.setText(DisplayCatalog.friendlyLabel(record.label));
            String size = record.millimeters == null
                    ? "尺寸 -- mm"
                    : String.format(Locale.CHINA, "尺寸 %.2f mm", record.millimeters);
            holder.tvMeta.setText(timeFormatter.format(new Date(record.receivedAt)) + " · " + size);
            holder.tvVerdict.setText(record.passed ? "合格" : "不合格");
            holder.tvVerdict.setTextColor(Color.parseColor(record.passed ? "#12A150" : "#E5484D"));
            holder.tvVerdict.setBackgroundResource(record.passed
                    ? R.drawable.bg_status_pass : R.drawable.bg_status_fail);

            boolean selected = selectedIds.contains(record.id);
            holder.checkBox.setOnCheckedChangeListener(null);
            holder.checkBox.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
            holder.checkBox.setChecked(selected);
            holder.checkBox.setOnCheckedChangeListener((buttonView, isChecked) ->
                    setRecordSelected(record.id, isChecked));
            holder.container.setBackgroundResource(selected
                    ? R.drawable.bg_record_row_selected : R.drawable.bg_record_row);
            holder.container.setOnClickListener(v -> {
                if (selectionMode) setRecordSelected(record.id, !selectedIds.contains(record.id));
            });
            return convertView;
        }
    }

    private static final class HeaderHolder {
        TextView tvDay;
        TextView tvSummary;
    }

    private static final class RecordHolder {
        View container;
        CheckBox checkBox;
        TextView tvLabel;
        TextView tvMeta;
        TextView tvVerdict;
    }
}
