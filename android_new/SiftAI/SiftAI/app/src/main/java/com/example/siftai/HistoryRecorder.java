package com.example.siftai;

import android.content.Context;

/**
 * MQTT 分发层的历史记录监听器。它只消费已解析完成的结果，不接触连接和 JSON 解析。
 */
public final class HistoryRecorder implements MqttManager.Listener {

    private static volatile HistoryRecorder instance;
    private final HistoryRepository repository;

    private HistoryRecorder(Context context) {
        repository = HistoryRepository.getInstance(context);
    }

    public static void install(Context context) {
        if (instance == null) {
            synchronized (HistoryRecorder.class) {
                if (instance == null) {
                    instance = new HistoryRecorder(context);
                    MqttManager.getInstance().addListener(instance);
                }
            }
        }
    }

    @Override
    public void onConnectionChanged(boolean connected) {
        // 历史库只记录生产结果。
    }

    @Override
    public void onResult(String ok, String label, String mm) {
        repository.recordResult(label, ok, mm);
    }

    @Override
    public void onStatus(MqttManager.StatusInfo status) {
        // 设备心跳是瞬时状态，不写入历史生产记录。
    }
}
