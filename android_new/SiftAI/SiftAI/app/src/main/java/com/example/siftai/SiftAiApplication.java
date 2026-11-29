package com.example.siftai;

import android.app.Application;

public final class SiftAiApplication extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        MqttManager.getInstance().start(this);
        HistoryRecorder.install(this);
    }
}
