package com.example.siftai;

import android.app.Activity;
import android.content.Intent;
import android.view.View;

/** 三个业务页共用的底部导航绑定与页面切换逻辑。 */
final class BottomNavigation {

    private static final int[] TAB_IDS = {
            R.id.layout_home,
            R.id.layout_chart,
            R.id.layout_category
    };

    private BottomNavigation() {
    }

    /** 绑定导航点击，并设置当前选中项。 */
    static void bind(Activity activity, int selectedTabId) {
        for (int tabId : TAB_IDS) {
            View tab = activity.findViewById(tabId);
            tab.setSelected(tabId == selectedTabId);
        }

        activity.findViewById(R.id.layout_home).setOnClickListener(
                view -> openTab(activity, selectedTabId, R.id.layout_home, MainActivity2.class));
        activity.findViewById(R.id.layout_chart).setOnClickListener(
                view -> openTab(activity, selectedTabId, R.id.layout_chart, chartActibity3.class));
        activity.findViewById(R.id.layout_category).setOnClickListener(
                view -> openTab(activity, selectedTabId, R.id.layout_category, categoryActivity4.class));
    }

    private static void openTab(Activity activity, int selectedTabId, int targetTabId,
                                Class<? extends Activity> targetActivity) {
        if (selectedTabId == targetTabId) return;

        Intent intent = new Intent(activity, targetActivity);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        activity.startActivity(intent);
        activity.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }
}
