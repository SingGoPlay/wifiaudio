package com.wifiaudio.michook;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 模块说明页：显示启用步骤与模块是否被 Xposed 框架加载 */
public class InfoActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("WiFiAudio 虚拟麦克风");
        title.setTextSize(22);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(title);

        TextView status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(0, pad / 2, 0, pad / 2);
        String xposed;
        try {
            int version = de.robv.android.xposed.XposedBridge.getXposedVersion();
            xposed = "已检测到 Xposed 框架，API " + version;
            status.setTextColor(Color.parseColor("#2E7D32"));
        } catch (Throwable t) {
            xposed = "未检测到 Xposed 框架，请在 LSPosed 中启用本模块";
            status.setTextColor(Color.parseColor("#C62828"));
        }
        status.setText(xposed);
        root.addView(status);

        TextView body = new TextView(this);
        body.setTextSize(15);
        body.setLineSpacing(0f, 1.2f);
        body.setText(
                "作用\n"
                        + "把 App 的录音输入（AudioRecord）换成另一台手机——WiFiAudio 接收端——经 WiFi 回传的麦克风声音，发射端自己的硬件麦克风不再使用。\n\n"
                        + "使用步骤\n"
                        + "1. 发射端：刷入 wifiaudio-ksu.zip（v3.12 及以上）并开启广播\n"
                        + "2. 发射端：在 LSPosed 里启用本模块，作用域勾选需要使用麦克风的 App（例如微信、QQ、游戏语音）\n"
                        + "3. 发射端：重新打开这些 App\n"
                        + "4. 接收端：连接发射端后打开「麦克风转发」并授予录音权限\n"
                        + "5. 当接收端麦克风转发在线时，已勾选的 App 录音就会使用接收端的麦克风；接收端关闭或断开后自动回退到发射端硬件麦克风\n\n"
                        + "说明\n"
                        + "• 覆盖走 AudioRecord 的 App（多数语音通话、录音、会议软件）\n"
                        + "• 不走 AudioRecord 的录音方式（如部分 App 用 MediaRecorder 录音）不受影响\n"
                        + "• 运营商电话的麦克风由基带处理，无法替换\n"
                        + "• 虚拟麦克风服务由发射端 WiFiAudio 服务提供，端口为 TCP 流端口 + 3（默认 47803），本机拉流端口 127.0.0.1:47804");
        root.addView(body);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        root.setGravity(Gravity.START);
    }
}
