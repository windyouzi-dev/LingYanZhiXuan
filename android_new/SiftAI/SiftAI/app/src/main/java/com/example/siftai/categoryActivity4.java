package com.example.siftai;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.cardview.widget.CardView;
import androidx.core.view.GestureDetectorCompat;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class categoryActivity4 extends AppCompatActivity implements HistoryRepository.Listener {

    // 1. 核心逻辑：设置默认为展开状态
    private boolean screwExpanded = true;
    private boolean nutExpanded = true;
    private boolean plasticExpanded = true;

    private CardView cardScrew, cardNut, cardPlastic;
    private LinearLayout layoutScrewSub, layoutNutSub, layoutPlasticSub;
    private TextView tvScrewTotal, tvNutTotal, tvPlasticTotal;
    private TextView tvScrewArrow, tvNutArrow, tvPlasticArrow;
    private TextView tvCategoryTotal, tvCategoryPass, tvCategoryNg, tvCategoryRate;
    private TextView tvDetailAction;
    
    private GestureDetectorCompat gestureDetector;
    private final SimpleDateFormat dayFormat =
            new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    static final int FLING_MIN_DISTANCE = 120;
    static final int FLING_MIN_VELOCITY = 200;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main4);

        initViews();
        setupClick();
        initGesture();
    }

    private void initViews() {
        cardScrew = findViewById(R.id.card_screw);
        cardNut = findViewById(R.id.card_nut);
        cardPlastic = findViewById(R.id.card_plastic);
        layoutScrewSub = findViewById(R.id.layout_screw_sub);
        layoutNutSub = findViewById(R.id.layout_nut_sub);
        layoutPlasticSub = findViewById(R.id.layout_plastic_sub);
        tvScrewTotal = findViewById(R.id.tv_screw_total);
        tvNutTotal = findViewById(R.id.tv_nut_total);
        tvPlasticTotal = findViewById(R.id.tv_plastic_total);
        tvScrewArrow = findViewById(R.id.tv_screw_arrow);
        tvNutArrow = findViewById(R.id.tv_nut_arrow);
        tvPlasticArrow = findViewById(R.id.tv_plastic_arrow);
        tvCategoryTotal = findViewById(R.id.tv_category_total);
        tvCategoryPass = findViewById(R.id.tv_category_pass);
        tvCategoryNg = findViewById(R.id.tv_category_ng);
        tvCategoryRate = findViewById(R.id.tv_category_rate);
        tvDetailAction = findViewById(R.id.tv_detail_action);

        BottomNavigation.bind(this, R.id.layout_category);
    }

    private void setupClick() {
        cardScrew.setOnClickListener(v -> toggleScrew());
        cardNut.setOnClickListener(v -> toggleNut());
        cardPlastic.setOnClickListener(v -> togglePlastic());
        tvDetailAction.setOnClickListener(v -> {
            startActivity(new Intent(this, RecordDetailActivity.class));
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        });
    }

    private void toggleScrew() {
        screwExpanded = !screwExpanded;
        layoutScrewSub.setVisibility(screwExpanded ? View.VISIBLE : View.GONE);
        tvScrewArrow.setText(screwExpanded ? "收起" : "展开");
    }

    private void toggleNut() {
        nutExpanded = !nutExpanded;
        layoutNutSub.setVisibility(nutExpanded ? View.VISIBLE : View.GONE);
        tvNutArrow.setText(nutExpanded ? "收起" : "展开");
    }

    private void togglePlastic() {
        plasticExpanded = !plasticExpanded;
        layoutPlasticSub.setVisibility(plasticExpanded ? View.VISIBLE : View.GONE);
        tvPlasticArrow.setText(plasticExpanded ? "收起" : "展开");
    }

    /** 分类页与识别明细共用 SQLite，删除明细后会重新汇总今日数据。 */
    private void loadHistoryStats() {
        HistoryRepository.getInstance(this).loadMonth(Calendar.getInstance(),
                new HistoryRepository.MonthCallback() {
                    @Override
                    public void onSuccess(HistoryRepository.MonthReport report) {
                        if (isFinishing() || isDestroyed()) return;
                        String today = dayFormat.format(new Date());
                        Map<String, int[]> stats = new HashMap<>();
                        int dayTotal = 0;
                        int dayPass = 0;
                        for (HistoryRepository.RecordEntry record : report.records) {
                            if (!today.equals(record.day)) continue;
                            // 顶部四个数字按“今日全部识别记录”统计，保证与识别明细条数一致。
                            dayTotal++;
                            if (record.passed) dayPass++;
                            String label = DisplayCatalog.normalize(record.label);
                            int[] value = stats.get(label);
                            if (value == null) value = new int[]{0, 0};
                            value[0]++;
                            if (record.passed) value[1]++;
                            stats.put(label, value);
                        }
                        renderStats(stats, dayTotal, dayPass);
                    }

                    @Override
                    public void onError(Exception error) {
                        if (isFinishing() || isDestroyed()) return;
                        tvScrewTotal.setText("读取失败");
                        tvNutTotal.setText("读取失败");
                        tvPlasticTotal.setText("读取失败");
                    }
                });
    }

    /**
     * 渲染分类汇总。
     *
     * @param stats    基础标签 → {总数, 合格数}，只含可归入三大类的标签
     * @param dayTotal 今日全部识别记录条数（含未识别类别），与识别明细口径一致
     * @param dayPass  今日全部合格件数
     */
    private void renderStats(Map<String, int[]> stats, int dayTotal, int dayPass) {

        int screwT = 0, screwP = 0, nutT = 0, nutP = 0, plasticT = 0, plasticP = 0;

        for (Map.Entry<String, int[]> e : stats.entrySet()) {
            int total = e.getValue()[0], pass = e.getValue()[1];
            switch (DisplayCatalog.categoryOf(e.getKey())) {
                case SCREW:
                    screwT += total;
                    screwP += pass;
                    break;
                case NUT:
                    nutT += total;
                    nutP += pass;
                    break;
                case PLASTIC:
                    plasticT += total;
                    plasticP += pass;
                    break;
                case UNKNOWN:
                default:
                    break;
            }
        }

        tvScrewTotal.setText("共 " + screwT + " 件 · 合格 " + screwP);
        tvNutTotal.setText("共 " + nutT + " 件 · 合格 " + nutP);
        tvPlasticTotal.setText("共 " + plasticT + " 件 · 合格 " + plasticP);

        int allTotal = dayTotal;
        int allPass = dayPass;
        int allNg = Math.max(0, allTotal - allPass);
        float passRate = allTotal == 0 ? 0f : allPass * 100f / allTotal;
        tvCategoryTotal.setText(String.valueOf(allTotal));
        tvCategoryPass.setText(String.valueOf(allPass));
        tvCategoryNg.setText(String.valueOf(allNg));
        tvCategoryRate.setText(String.format(java.util.Locale.getDefault(), "%.1f%%", passRate));

        fillSubList(layoutScrewSub, stats, new String[]{"M8_m", "M10_m"});
        fillSubList(layoutNutSub, stats, new String[]{"M8_f", "M10_f"});
        fillSubList(layoutPlasticSub, stats, new String[]{"P_R", "P_B", "P_Y"});
    }

    private void fillSubList(LinearLayout layout, Map<String, int[]> stats, String[] keys) {
        layout.removeAllViews();
        for (int i = 0; i < keys.length; i++) {
            int[] value = stats.get(keys[i]);
            if (value == null) value = new int[]{0, 0};
            addSubRow(layout, DisplayCatalog.friendlyLabel(keys[i]), value[0], value[1]);
        }
    }

    private void addSubRow(LinearLayout parent, String name, int total, int pass) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(9), dp(10), dp(9));

        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.parseColor("#F8FAFC"));
        background.setCornerRadius(dp(8));
        row.setBackground(background);
        
        TextView tvName = new TextView(this);
        tvName.setText(name);
        tvName.setTextColor(Color.parseColor("#344054"));
        tvName.setTextSize(13f);
        tvName.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));

        TextView tvCount = new TextView(this);
        float rate = total == 0 ? 0f : pass * 100f / total;
        tvCount.setText(String.format(java.util.Locale.getDefault(),
                "总数 %d · 合格 %d · %.1f%%", total, pass, rate));
        tvCount.setTextColor(Color.parseColor("#667085"));
        tvCount.setTextSize(10f);

        row.addView(tvName);
        row.addView(tvCount);

        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.bottomMargin = dp(7);
        parent.addView(row, rowParams);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onStart() {
        super.onStart();
        HistoryRepository.getInstance(this).addListener(this);
        loadHistoryStats();
    }

    @Override
    protected void onStop() {
        HistoryRepository.getInstance(this).removeListener(this);
        super.onStop();
    }

    @Override
    public void onHistoryChanged() {
        loadHistoryStats();
    }

    private void initGesture() {
        gestureDetector = new GestureDetectorCompat(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e2.getX() - e1.getX() > FLING_MIN_DISTANCE && Math.abs(velocityX) > FLING_MIN_VELOCITY) {
                    finish();
                    overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.slide_out_right);
                    return true;
                }
                return false;
            }
        });
    }

    @Override public boolean onTouchEvent(MotionEvent event) { return gestureDetector.onTouchEvent(event); }
}
