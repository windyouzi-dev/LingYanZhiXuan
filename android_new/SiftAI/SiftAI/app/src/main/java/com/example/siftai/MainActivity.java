package com.example.siftai;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity implements View.OnClickListener {

    TextView tvTitle;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);

        tvTitle = findViewById(R.id.tv_title);
        tvTitle.setOnClickListener(this);

        // 依然在首页启动全局 MQTT 连接，保证后台静默连接
        MqttManager.getInstance().start(this);
    }

    @Override
    public void onClick(View v) {
        if (v.getId() == R.id.tv_title) {
            Intent intent = new Intent(MainActivity.this, MainActivity2.class);
            startActivity(intent);
        }
    }
}
