package app.bluetime;

import android.Manifest;
import android.app.*;
import android.bluetooth.BluetoothAdapter;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.webkit.*;
import android.widget.FrameLayout;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

public class MainActivity extends Activity {
    private static final int IMPORT = 2, PERMISSIONS = 3;
    private BlueTime app;
    private WebView browser;
    private FrameLayout root;
    private String targetId;
    private static final String BASE = "https://bluetime.invalid/";

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        app = (BlueTime)getApplication();
        if (saved != null) targetId = saved.getString("target");
        root = new FrameLayout(this);
        browser = new WebView(this);
        root.addView(browser);
        bars(false);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view,i) -> {
                android.graphics.Insets pad = i.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(pad.left,pad.top,pad.right,pad.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        setContentView(root);
        WebSettings web = browser.getSettings();
        web.setJavaScriptEnabled(true);
        web.setDomStorageEnabled(true);
        web.setAllowFileAccess(false);
        web.setAllowContentAccess(false);
        web.setBlockNetworkLoads(true);
        browser.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                String url = req.getUrl().toString();
                if (url.equals(BASE+"index.html") || url.equals(BASE+"style.css") || url.equals(BASE+"app.js")) {
                    String name = url.substring(BASE.length());
                    String mime = name.endsWith("html") ? "text/html" :
                            name.endsWith("js") ? "application/javascript" : "text/css";
                    try { return new WebResourceResponse(mime,"UTF-8",getAssets().open(name)); }
                    catch (IOException ignored) { }
                }
                return new WebResourceResponse("text/plain","UTF-8",null);
            }
        });
        browser.addJavascriptInterface(new Bridge(), "BlueTime");
        browser.loadUrl(BASE + "index.html");
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0,this::back);
        }
    }

    private void bars(boolean dark) {
        root.setBackgroundColor(Color.parseColor(dark ? "#0D172B" : "#EAF3FF"));
        int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            int appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (c != null) c.setSystemBarsAppearance(dark ? 0 : appearance, appearance);
        } else getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : flags);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("target",targetId);
    }

    private void back() {
        browser.evaluateJavascript("window.blueTimeBack && window.blueTimeBack()", value -> {
            if (!"true".equals(value)) moveTaskToBack(true);
        });
    }

    @Override public void onBackPressed() { back(); }

    @Override protected void onDestroy() {
        root.removeAllViews();
        browser.removeJavascriptInterface("BlueTime");
        browser.destroy();
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!app.auto()) return;
        if (app.allowed()) app.ensureRecorder("activity");
        else if (app.firstPermissionPrompt()) startRecording();
    }

    private void startRecording() {
        app.setAuto(true);
        if (!app.allowed()) {
            String[] permissions = Build.VERSION.SDK_INT >= 33 ?
                new String[]{Manifest.permission.BLUETOOTH_CONNECT,Manifest.permission.POST_NOTIFICATIONS}
                : new String[]{Manifest.permission.BLUETOOTH_CONNECT};
            requestPermissions(permissions,PERMISSIONS);
            return;
        }
        if (app.adapter == null) { app.tell("设备不支持蓝牙"); return; }
        app.ensureRecorder("activity");
    }

    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(request,permissions,results);
        if (request == PERMISSIONS) {
            if (app.allowed()) startRecording();
            else app.tell("需要允许附近设备权限，可在应用设置中开启");
        }
    }

    private class Bridge {
        @JavascriptInterface public String getState() {
            try { return app.state().toString(); }
            catch (Exception ex) {
                android.util.Log.e("BlueTime","State unavailable",ex);
                return "{}";
            }
        }
        @JavascriptInterface public void action(String name, String json) {
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                try {
                    JSONObject args = new JSONObject(json);
                    switch (name) {
                        case "theme": bars(args.optBoolean("dark")); break;
                        case "start": startRecording(); break;
                        case "stop":
                            app.setAuto(false);
                            stopService(new Intent(MainActivity.this,Recorder.class));
                            break;
                        case "refresh":
                            if (app.adapter != null && app.allowed() && !app.adapter.isEnabled())
                                startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
                            else app.ensureRecorder("activity");
                            break;
                        case "settings":
                            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:"+getPackageName()))); break;
                        case "select": app.select(args.getString("id")); break;
                        case "save": app.save(args); app.tell("耳机档案已保存"); break;
                        case "import":
                            targetId = app.state().getString("id");
                            if (targetId.isEmpty()) { app.tell("请先选择耳机"); break; }
                            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                                .putExtra(Intent.EXTRA_LOCAL_ONLY, true),IMPORT);
                            break;
                    }
                } catch (IllegalArgumentException e) { app.tell(e.getMessage()); }
                  catch (Exception e) { app.tell("操作未完成，请检查蓝牙及应用权限"); }
            });
        }
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (result != RESULT_OK) return;
        if (request != IMPORT || data == null || data.getData() == null || targetId == null) return;
        final Uri uri = data.getData();
        final String id = targetId;
        targetId = null;
        if (!"content".equals(uri.getScheme())) { app.tell("请选择本地文件"); return; }
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (out.size() + n > 2097152) throw new IllegalArgumentException("文件不能超过 2 MB");
                    out.write(buf,0,n);
                }
                int count = app.importData(id, new JSONObject(out.toString("UTF-8")));
                app.tell(count == 0 ? "没有可新增的完整记录" : "已导入 " + count + " 段连接记录");
            } catch (IllegalArgumentException e) { app.tell(e.getMessage()); }
              catch (Exception e) { app.tell("读取失败，请检查历史文件格式"); }
        },"history-import").start();
    }
}
