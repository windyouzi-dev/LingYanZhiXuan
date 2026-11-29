package com.example.siftai;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.json.JSONObject;

import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

public class MqttManager {

    public static final String TOPIC_RESULT = "lingyan/result";
    public static final String TOPIC_STATUS = "lingyan/status";
    private static final String MQTT_HOST = "tcp://broker.emqx.io:1883";
    private static final long RETRY_DELAY_MS = 5000;

    public static class StatusInfo {
        public final int ir1, ir2, push;
        public final int box1, box2, box3;
        public final String ip;
        public StatusInfo(int ir1, int ir2, int push, int box1, int box2, int box3, String ip) {
            this.ir1 = ir1; this.ir2 = ir2; this.push = push;
            this.box1 = box1; this.box2 = box2; this.box3 = box3;
            this.ip = ip;
        }
    }

    public interface Listener {
        void onConnectionChanged(boolean connected);
        void onResult(String ok, String label, String mm);
        void onStatus(StatusInfo s);
    }

    private static final MqttManager INSTANCE = new MqttManager();
    public static MqttManager getInstance() { return INSTANCE; }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    private MqttClient client;
    private volatile boolean connected = false;
    private volatile boolean subscribed = false;
    private volatile String lastError = "";
    private boolean started = false;
    private MqttManager() {}

    public synchronized void start(Context ctx) {
        if (started) return;
        started = true;

        try {
            String clientId = "SiftAI_" + System.currentTimeMillis() + "_" + new Random().nextInt(1000);
            client = new MqttClient(MQTT_HOST, clientId, new MemoryPersistence());

            MqttConnectOptions opts = new MqttConnectOptions();
            opts.setCleanSession(true);
            opts.setConnectionTimeout(15);
            opts.setKeepAliveInterval(30);
            opts.setAutomaticReconnect(false);

            client.setCallback(new MqttCallback() {
                @Override
                public void connectionLost(Throwable cause) {
                    Log.e("MQTT", "Connection Lost");
                    setConnected(false);
                }

                @Override
                public void messageArrived(String topic, MqttMessage message) {
                    try {
                        if (!connected) {
                            connected = true;
                            main.post(() -> { for (Listener l : listeners) l.onConnectionChanged(true); });
                        }

                        String payload = new String(message.getPayload(), "UTF-8");
                        JSONObject json = new JSONObject(payload);

                        if (TOPIC_RESULT.equals(topic)) {
                            final String ok = json.optString("ok", "NG");
                            final String label = json.optString("label", "Unknown");
                            final String mm = json.optString("mm", "-");
                            main.post(() -> {
                                for (Listener l : listeners) l.onResult(ok, label, mm);
                            });
                        } else if (TOPIC_STATUS.equals(topic)) {
                            final StatusInfo s = new StatusInfo(
                                    json.optInt("ir1", 0), json.optInt("ir2", 0),
                                    json.optInt("push", 0),
                                    json.optInt("box1", 0), json.optInt("box2", 0), json.optInt("box3", 0),
                                    json.optString("ip", ""));
                            main.post(() -> { for (Listener l : listeners) l.onStatus(s); });
                        }
                    } catch (Exception e) {
                        Log.e("MQTT", "Parse error");
                    }
                }

                @Override
                public void deliveryComplete(IMqttDeliveryToken token) {}
            });

            new Thread(() -> {
                while (true) {
                    try {
                        if (client != null && !client.isConnected()) {
                            client.connect(opts);
                            setConnected(true);
                        } else if (client != null && client.isConnected()) {
                            if (!connected) setConnected(true);
                        }

                        if (client != null && client.isConnected() && !subscribed) {
                            client.subscribe(new String[]{TOPIC_RESULT, TOPIC_STATUS}, new int[]{0, 0});
                            subscribed = true;
                        }
                    } catch (MqttException e) {
                        lastError = "code=" + e.getReasonCode() + " " + e.getMessage();
                        Log.e("MQTT", "connect failed: " + lastError);
                        if (client != null && !client.isConnected()) setConnected(false);
                    } catch (Exception e) {
                        lastError = e.toString();
                        Log.e("MQTT", "connect failed: " + lastError);
                        if (client != null && !client.isConnected()) setConnected(false);
                    }
                    try { Thread.sleep(RETRY_DELAY_MS); } catch (InterruptedException e) { break; }
                }
            }, "mqtt-keepalive").start();

        } catch (MqttException e) {
            Log.e("MQTT", "Init failed");
        }
    }

    public boolean isConnected() { 
        return connected || (client != null && client.isConnected()); 
    }

    public String getLastError() { return lastError; }

    public void addListener(Listener l) { if (l != null && !listeners.contains(l)) listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    private void setConnected(final boolean c) {
        connected = c;
        if (!c) subscribed = false;
        main.post(() -> { for (Listener l : listeners) l.onConnectionChanged(c); });
    }

}
