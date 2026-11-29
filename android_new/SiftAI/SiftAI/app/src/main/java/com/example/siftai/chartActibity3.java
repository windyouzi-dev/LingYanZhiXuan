package com.example.siftai;

import android.annotation.SuppressLint;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.cardview.widget.CardView;
import androidx.core.view.GestureDetectorCompat;

import com.github.mikephil.charting.charts.LineChart;
import com.github.mikephil.charting.components.Description;
import com.github.mikephil.charting.components.XAxis;
import com.github.mikephil.charting.components.YAxis;
import com.github.mikephil.charting.data.Entry;
import com.github.mikephil.charting.data.LineData;
import com.github.mikephil.charting.data.LineDataSet;
import com.github.mikephil.charting.formatter.ValueFormatter;
import com.google.android.material.button.MaterialButtonToggleGroup;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class chartActibity3 extends AppCompatActivity
        implements View.OnClickListener, HistoryRepository.Listener {

    private enum Metric {
        TOTAL,
        PASS,
        FAIL,
        RATE
    }

    private static final int FLING_MIN_DISTANCE = 120;
    private static final int FLING_MIN_VELOCITY = 200;
    private static final long LIVE_REFRESH_DELAY_MS = 250L;

    private TextView tvTotal, tvPass, tvFail, tvRate;
    private TextView tvTotalLabel, tvPassLabel, tvFailLabel, tvRateLabel;
    private TextView tvChartTitle, tvHistoryMeta, tvRangeSummary;
    private LineChart lineChartRate;
    private CardView cardTotal, cardPass, cardFail, cardRate;
    private MaterialButtonToggleGroup rangeGroup;
    private GestureDetectorCompat gestureDetector;

    private HistoryRepository.Period currentPeriod = HistoryRepository.Period.TODAY;
    private Metric currentMetric = Metric.RATE;
    private HistoryRepository.Report currentReport;
    private int loadGeneration;

    private final Handler refreshHandler = new Handler(Looper.getMainLooper());
    private final Runnable pendingReload = new Runnable() {
        @Override
        public void run() {
            loadReport();
        }
    };

    @SuppressLint("MissingInflatedId")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main3);

        bindViews();
        setupActions();
        initLineChartStyle();
        initGesture();
        BottomNavigation.bind(this, R.id.layout_chart);
        selectMetric(Metric.RATE);
        syncPeriodFromSelection();
    }

    @Override
    protected void onStart() {
        super.onStart();
        HistoryRepository.getInstance(this).addListener(this);
        loadReport();
    }

    @Override
    protected void onStop() {
        HistoryRepository.getInstance(this).removeListener(this);
        super.onStop();
    }

    private void bindViews() {
        tvTotal = findViewById(R.id.tv_total);
        tvPass = findViewById(R.id.tv_pass);
        tvFail = findViewById(R.id.tv_fail);
        tvRate = findViewById(R.id.tv_rate);
        tvTotalLabel = findViewById(R.id.tv_total_label);
        tvPassLabel = findViewById(R.id.tv_pass_label);
        tvFailLabel = findViewById(R.id.tv_fail_label);
        tvRateLabel = findViewById(R.id.tv_rate_label);
        tvChartTitle = findViewById(R.id.tv_chart_title);
        tvHistoryMeta = findViewById(R.id.tv_history_meta);
        tvRangeSummary = findViewById(R.id.tv_range_summary);
        lineChartRate = findViewById(R.id.line_chart_rate);

        cardTotal = findViewById(R.id.card_total);
        cardPass = findViewById(R.id.card_pass);
        cardFail = findViewById(R.id.card_fail);
        cardRate = findViewById(R.id.card_rate);
        rangeGroup = findViewById(R.id.range_group);
    }

    private void setupActions() {
        findViewById(R.id.btn_refresh).setOnClickListener(this);
        cardTotal.setOnClickListener(this);
        cardPass.setOnClickListener(this);
        cardFail.setOnClickListener(this);
        cardRate.setOnClickListener(this);

        rangeGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            syncPeriodFromSelection();
            loadReport();
        });
    }

    private void loadReport() {
        refreshHandler.removeCallbacks(pendingReload);
        final int generation = ++loadGeneration;
        tvHistoryMeta.setText("正在读取本机历史数据库...");

        HistoryRepository.getInstance(this).loadReport(currentPeriod, new HistoryRepository.Callback() {
            @Override
            public void onSuccess(HistoryRepository.Report report) {
                if (isFinishing() || isDestroyed() || generation != loadGeneration) return;
                currentReport = report;
                renderReport(report);
            }

            @Override
            public void onError(Exception error) {
                if (isFinishing() || isDestroyed() || generation != loadGeneration) return;
                currentReport = null;
                lineChartRate.clear();
                lineChartRate.setNoDataText("历史数据读取失败");
                lineChartRate.invalidate();
                tvHistoryMeta.setText("读取失败：" + error.getClass().getSimpleName());
            }
        });
    }

    private void renderReport(HistoryRepository.Report report) {
        HistoryRepository.Summary summary = report.summary;
        tvTotal.setText(String.valueOf(summary.total));
        tvPass.setText(String.valueOf(summary.pass));
        tvFail.setText(String.valueOf(summary.fail));
        tvRate.setText(String.format(Locale.getDefault(), "%.1f%%", summary.passRate));

        String periodLabel = periodLabel();
        tvTotalLabel.setText(periodLabel + "总数");
        tvPassLabel.setText(periodLabel + "合格");
        tvFailLabel.setText(periodLabel + "不合格");
        tvRateLabel.setText(periodLabel + "合格率");
        tvHistoryMeta.setText("本地历史库 · 最近更新 " + formatTimestamp(System.currentTimeMillis()));
        tvRangeSummary.setText(formatRange(report.startAt, report.endAt));
        renderChart(report);
    }

    private void renderChart(HistoryRepository.Report report) {
        tvChartTitle.setText(periodLabel() + metricLabel() + "趋势");

        if (report.summary.total == 0) {
            lineChartRate.clear();
            lineChartRate.setNoDataText("该统计周期暂无生产记录");
            lineChartRate.invalidate();
            return;
        }

        List<Entry> entries = new ArrayList<>(report.points.size());
        float maxValue = 0f;
        for (int i = 0; i < report.points.size(); i++) {
            float value = metricValue(report.points.get(i));
            entries.add(new Entry(i, value));
            maxValue = Math.max(maxValue, value);
        }

        LineDataSet dataSet = new LineDataSet(entries, metricLabel());
        int color = metricColor(currentMetric);
        dataSet.setColor(color);
        dataSet.setLineWidth(2.2f);
        dataSet.setMode(LineDataSet.Mode.LINEAR);
        dataSet.setDrawCircles(report.points.size() <= 14);
        dataSet.setCircleColor(color);
        dataSet.setCircleRadius(3.2f);
        dataSet.setDrawCircleHole(false);
        dataSet.setDrawValues(false);
        dataSet.setDrawFilled(true);
        dataSet.setFillColor(color);
        dataSet.setFillAlpha(28);
        dataSet.setHighlightEnabled(true);
        dataSet.setHighLightColor(color);
        dataSet.setHighlightLineWidth(1f);

        lineChartRate.setData(new LineData(dataSet));

        XAxis xAxis = lineChartRate.getXAxis();
        xAxis.setAxisMinimum(0f);
        xAxis.setAxisMaximum(Math.max(1f, report.points.size() - 1f));
        xAxis.setLabelCount(report.hourly ? 6 : Math.min(report.points.size(), 7), true);
        xAxis.setValueFormatter(new ValueFormatter() {
            @Override
            public String getFormattedValue(float value) {
                int index = Math.round(value);
                if (index < 0 || index >= report.points.size()) return "";
                SimpleDateFormat formatter = new SimpleDateFormat(
                        report.hourly ? "HH:mm" : "MM-dd", Locale.getDefault());
                return formatter.format(new Date(report.points.get(index).bucketStart));
            }
        });

        YAxis leftAxis = lineChartRate.getAxisLeft();
        leftAxis.setAxisMinimum(0f);
        leftAxis.setAxisMaximum(currentMetric == Metric.RATE ? 100f : niceAxisMaximum(maxValue));
        leftAxis.setValueFormatter(new ValueFormatter() {
            @Override
            public String getFormattedValue(float value) {
                return currentMetric == Metric.RATE
                        ? String.format(Locale.getDefault(), "%.0f%%", value)
                        : String.format(Locale.getDefault(), "%.0f", value);
            }
        });
        lineChartRate.notifyDataSetChanged();
        lineChartRate.invalidate();
    }

    private float metricValue(HistoryRepository.TrendPoint point) {
        switch (currentMetric) {
            case TOTAL:
                return point.total;
            case PASS:
                return point.pass;
            case FAIL:
                return point.fail;
            case RATE:
            default:
                return point.passRate();
        }
    }

    private int metricColor(Metric metric) {
        switch (metric) {
            case PASS:
                return Color.parseColor("#12A150");
            case FAIL:
                return Color.parseColor("#E5484D");
            case RATE:
                return Color.parseColor("#F59E0B");
            case TOTAL:
            default:
                return Color.parseColor("#1677FF");
        }
    }

    private String metricLabel() {
        switch (currentMetric) {
            case TOTAL:
                return "总数";
            case PASS:
                return "合格数";
            case FAIL:
                return "不合格数";
            case RATE:
            default:
                return "合格率";
        }
    }

    private String periodLabel() {
        switch (currentPeriod) {
            case LAST_7_DAYS:
                return "近7日";
            case LAST_30_DAYS:
                return "近30日";
            case TODAY:
            default:
                return "今日";
        }
    }

    private void syncPeriodFromSelection() {
        int checkedId = rangeGroup.getCheckedButtonId();
        if (checkedId == R.id.btn_range_7d) {
            currentPeriod = HistoryRepository.Period.LAST_7_DAYS;
        } else if (checkedId == R.id.btn_range_30d) {
            currentPeriod = HistoryRepository.Period.LAST_30_DAYS;
        } else {
            currentPeriod = HistoryRepository.Period.TODAY;
        }
    }

    private void selectMetric(Metric metric) {
        currentMetric = metric;
        int selectedColor = Color.parseColor("#EAF3FF");
        CardView[] cards = {cardTotal, cardPass, cardFail, cardRate};
        for (CardView card : cards) {
            boolean selected = (metric == Metric.TOTAL && card == cardTotal)
                    || (metric == Metric.PASS && card == cardPass)
                    || (metric == Metric.FAIL && card == cardFail)
                    || (metric == Metric.RATE && card == cardRate);
            card.setCardBackgroundColor(selected ? selectedColor : Color.WHITE);
            card.setCardElevation(selected ? 4f : 1f);
        }
        if (currentReport != null) renderChart(currentReport);
    }

    private float niceAxisMaximum(float value) {
        if (value <= 10f) return 10f;
        float step = value <= 100f ? 10f : value <= 1000f ? 100f : 1000f;
        return (float) (Math.ceil(value * 1.12f / step) * step);
    }

    private String formatRange(long startAt, long endAt) {
        SimpleDateFormat formatter = new SimpleDateFormat("M月d日 HH:mm", Locale.getDefault());
        return formatter.format(new Date(startAt)) + "  -  " + formatter.format(new Date(endAt - 1));
    }

    private String formatTimestamp(long timestamp) {
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(new Date(timestamp));
    }

    private void initLineChartStyle() {
        Description description = new Description();
        description.setEnabled(false);
        lineChartRate.setDescription(description);
        lineChartRate.getLegend().setEnabled(false);
        lineChartRate.setDoubleTapToZoomEnabled(false);
        lineChartRate.setPinchZoom(false);
        lineChartRate.setScaleEnabled(false);
        lineChartRate.setTouchEnabled(true);
        lineChartRate.setDragEnabled(false);
        lineChartRate.setNoDataTextColor(Color.parseColor("#77808F"));
        lineChartRate.setExtraOffsets(0f, 8f, 8f, 0f);

        XAxis xAxis = lineChartRate.getXAxis();
        xAxis.setPosition(XAxis.XAxisPosition.BOTTOM);
        xAxis.setDrawGridLines(false);
        xAxis.setDrawAxisLine(true);
        xAxis.setAxisLineColor(Color.parseColor("#D7DEE8"));
        xAxis.setTextColor(Color.parseColor("#667085"));
        xAxis.setTextSize(10f);
        xAxis.setGranularity(1f);
        xAxis.setAvoidFirstLastClipping(true);

        YAxis leftAxis = lineChartRate.getAxisLeft();
        leftAxis.setAxisMinimum(0f);
        leftAxis.setTextColor(Color.parseColor("#667085"));
        leftAxis.setTextSize(10f);
        leftAxis.setGridColor(Color.parseColor("#E9EEF5"));
        leftAxis.setAxisLineColor(Color.TRANSPARENT);
        leftAxis.enableGridDashedLine(6f, 6f, 0f);
        lineChartRate.getAxisRight().setEnabled(false);
    }

    private void initGesture() {
        gestureDetector = new GestureDetectorCompat(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e1 != null && e2.getX() - e1.getX() > FLING_MIN_DISTANCE
                        && Math.abs(velocityX) > FLING_MIN_VELOCITY
                        && Math.abs(velocityX) > Math.abs(velocityY)) {
                    finish();
                    overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.slide_out_right);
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

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.btn_refresh) {
            loadReport();
        } else if (id == R.id.card_total) {
            selectMetric(Metric.TOTAL);
        } else if (id == R.id.card_pass) {
            selectMetric(Metric.PASS);
        } else if (id == R.id.card_fail) {
            selectMetric(Metric.FAIL);
        } else if (id == R.id.card_rate) {
            selectMetric(Metric.RATE);
        }
    }

    @Override
    public void onHistoryChanged() {
        refreshHandler.removeCallbacks(pendingReload);
        refreshHandler.postDelayed(pendingReload, LIVE_REFRESH_DELAY_MS);
    }

    @Override
    protected void onDestroy() {
        refreshHandler.removeCallbacks(pendingReload);
        super.onDestroy();
    }
}
