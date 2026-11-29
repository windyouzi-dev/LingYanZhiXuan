package com.example.siftai;

import android.content.Intent;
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
import androidx.core.view.GestureDetectorCompat;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity2 extends AppCompatActivity
        implements MqttManager.Listener, HistoryRepository.Listener {

    TextView tv_deviceCon, tvConnDetail, tvBelt, tvCamera, tvIr1, tvIr2, tvMagnet, tvDebugLog, tvBox1, tvBox2, tvBox3;
    GestureDetectorCompat gestureDetector;
    static final int FLING_MIN_DISTANCE = 120;
    static final int FLING_MIN_VELOCITY = 200;

    private static final long HB_TIMEOUT_MS = 15000;   

    private long lastStatusMs = 0;       
    private String espIp = "";           
    private boolean ir1Blocked = false;  
    private boolean ir2Blocked = false;  
    private boolean pushActive = false;  
    private int box1Count = 0, box2Count = 0, box3Count = 0;

    private String lastLabel = "等待识别";
    private int todayTotal = 0;

    private final List<String> logList = new ArrayList<>();
    private final SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
    private final SimpleDateFormat dayFormat =
            new SimpleDateFormat("yyyy-MM-dd", Locale.US);

    private final Handler hbHandler = new Handler(Looper.getMainLooper());
    private final Runnable hbTicker = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            hbHandler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main2);

        tv_deviceCon = findViewById(R.id.device_status);
        tvConnDetail = findViewById(R.id.tv_conn_detail);
        tvBelt = findViewById(R.id.tv_belt);
        tvCamera = findViewById(R.id.tv_camera);
        tvIr1 = findViewById(R.id.tv_ir1);
        tvIr2 = findViewById(R.id.tv_ir2);
        tvMagnet = findViewById(R.id.tv_magnet);
        tvDebugLog = findViewById(R.id.tv_debug_log);
        tvBox1 = findViewById(R.id.tv_box1);
        tvBox2 = findViewById(R.id.tv_box2);
        tvBox3 = findViewById(R.id.tv_box3);
        
        tvDebugLog.setOnClickListener(v -> openCategoryInfo());
        findViewById(R.id.tv_info_link).setOnClickListener(v -> openCategoryInfo());

        initGesture();
        BottomNavigation.bind(this, R.id.layout_home);

        MqttManager.getInstance().start(getApplicationContext());
        MqttManager.getInstance().addListener(this);
        refreshUi();
        hbHandler.postDelayed(hbTicker, 1000);
    }

    @Override
    protected void onStart() {
        super.onStart();
        HistoryRepository.getInstance(this).addListener(this);
        loadHistorySnapshot();
    }

    @Override
    protected void onStop() {
        HistoryRepository.getInstance(this).removeListener(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        MqttManager.getInstance().removeListener(this);
        hbHandler.removeCallbacks(hbTicker);
    }

    @Override
    public void onConnectionChanged(boolean connected) {
        refreshUi();
    }

    private void openCategoryInfo() {
        startActivity(new Intent(this, categoryInfoActivity5.class));
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    @Override
    public void onResult(String ok, String label, String mm) {
        // 数据入库成功后由 HistoryRepository 统一通知，避免日志先于明细更新。
    }

    @Override
    public void onStatus(MqttManager.StatusInfo s) {
        lastStatusMs = System.currentTimeMillis();
        espIp = s.ip;
        ir1Blocked = s.ir1 != 0;
        ir2Blocked = s.ir2 != 0;
        pushActive = s.push != 0;
        box1Count = s.box1;
        box2Count = s.box2;
        box3Count = s.box3;
        refreshUi();
    }

    @Override
    public void onHistoryChanged() {
        loadHistorySnapshot();
    }

    /** 首页的今日总数和事件日志均从明细使用的同一个 SQLite 数据库读取。 */
    private void loadHistorySnapshot() {
        HistoryRepository.getInstance(this).loadMonth(Calendar.getInstance(),
                new HistoryRepository.MonthCallback() {
                    @Override
                    public void onSuccess(HistoryRepository.MonthReport report) {
                        if (isFinishing() || isDestroyed()) return;
                        String today = dayFormat.format(new Date());
                        logList.clear();
                        todayTotal = 0;
                        lastLabel = "等待识别";

                        for (HistoryRepository.RecordEntry record : report.records) {
                            if (!today.equals(record.day)) continue;
                            todayTotal++;
                            if (todayTotal > 50) continue;

                            String verdict = record.passed ? "合格" : "不合格";
                            String size = record.millimeters == null
                                    ? "尺寸 -- mm"
                                    : String.format(Locale.CHINA, "尺寸 %.2f mm", record.millimeters);
                            logList.add("[" + sdf.format(new Date(record.receivedAt)) + "] "
                                    + DisplayCatalog.friendlyLabel(record.label)
                                    + " · " + verdict + " · " + size);
                        }

                        if (!report.records.isEmpty()
                                && today.equals(report.records.get(0).day)) {
                            lastLabel = DisplayCatalog.friendlyLabel(report.records.get(0).label);
                        }
                        renderHistoryLog();
                        refreshUi();
                    }

                    @Override
                    public void onError(Exception error) {
                        if (isFinishing() || isDestroyed()) return;
                        tvDebugLog.setText("读取本机识别明细失败，请稍后重试");
                    }
                });
    }

    private void renderHistoryLog() {
        if (logList.isEmpty()) {
            tvDebugLog.setText("今日暂无识别记录");
            return;
        }
        StringBuilder text = new StringBuilder();
        for (String line : logList) text.append(line).append('\n');
        tvDebugLog.setText(text.toString());
    }

    private void refreshUi() {
        long now = System.currentTimeMillis();
        boolean hbAlive = (now - lastStatusMs) < HB_TIMEOUT_MS;
        boolean mqttConnected = MqttManager.getInstance().isConnected();

        if (hbAlive) {
            String res = String.format(Locale.getDefault(), "在线 | 今日识别 %d 件 | 最新:%s",
                todayTotal, lastLabel);
            tv_deviceCon.setText(res);
            tv_deviceCon.setTextColor(Color.parseColor("#00C853"));
            long ago = Math.max(0, (now - lastStatusMs) / 1000);
            tvConnDetail.setText("ESP32 IP: " + (espIp.isEmpty() ? "--" : espIp) + " (" + ago + "s前活动)");
        } else if (mqttConnected) {
            tv_deviceCon.setText("已连接云服务器");
            tv_deviceCon.setTextColor(Color.parseColor("#1677FF"));
            tvConnDetail.setText("等待 ESP32 上报...请检查设备联网");
        } else {
            tv_deviceCon.setText("正在连接服务器...");
            tv_deviceCon.setTextColor(Color.parseColor("#FF4444"));
            String err = MqttManager.getInstance().getLastError();
            tvConnDetail.setText(err.isEmpty()
                    ? "请检查手机是否开启移动数据或WiFi"
                    : "错误: " + err);
        }

        if (hbAlive) {
            tvBelt.setText("运行中"); tvBelt.setTextColor(Color.parseColor("#00C853"));
            tvCamera.setText("在线"); tvCamera.setTextColor(Color.parseColor("#00C853"));
            tvIr1.setText(ir1Blocked ? "挡光" : "正常");
            tvIr1.setTextColor(ir1Blocked ? Color.parseColor("#FF8800") : Color.parseColor("#00C853"));
            tvIr2.setText(ir2Blocked ? "挡光" : "正常");
            tvIr2.setTextColor(ir2Blocked ? Color.parseColor("#FF8800") : Color.parseColor("#00C853"));
            tvMagnet.setText(pushActive ? "推料中" : "待机");
            tvMagnet.setTextColor(pushActive ? Color.parseColor("#2196F3") : Color.parseColor("#00C853"));
            tvBox1.setText(box1Count + " 件");
            tvBox2.setText(box2Count + " 件");
            tvBox3.setText(box3Count + " 件");
            tvBox1.setTextColor(Color.parseColor("#333333"));
            tvBox2.setTextColor(Color.parseColor("#333333"));
            tvBox3.setTextColor(Color.parseColor("#333333"));
        } else {
            int gray = Color.parseColor("#888888");
            tvBelt.setText("未知"); tvCamera.setText("空闲"); tvIr1.setText("未知"); tvIr2.setText("未知"); tvMagnet.setText("未知");
            tvBelt.setTextColor(gray); tvCamera.setTextColor(gray); tvIr1.setTextColor(gray); tvIr2.setTextColor(gray); tvMagnet.setTextColor(gray);
            tvBox1.setText("--"); tvBox2.setText("--"); tvBox3.setText("--");
            tvBox1.setTextColor(gray); tvBox2.setTextColor(gray); tvBox3.setTextColor(gray);
        }
    }

    private void initGesture() {
        gestureDetector = new GestureDetectorCompat(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e2.getX() - e1.getX() > FLING_MIN_DISTANCE && Math.abs(velocityX) > FLING_MIN_VELOCITY) {
                    finish(); overridePendingTransition(0, android.R.anim.slide_out_right);
                    return true;
                }
                return false;
            }
        });
    }

    @Override public boolean onTouchEvent(MotionEvent event) { return gestureDetector.onTouchEvent(event); }

}
