package app.freevpnhub.client;

import android.content.Intent;
import android.net.VpnService;
import androidx.activity.result.ActivityResult;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = "SingBox")
public class SingBoxPlugin extends Plugin {
    @PluginMethod
    public void connect(PluginCall call) {
        String config = call.getString("config");
        if (config == null || config.trim().isEmpty()) {
            call.reject("Не передана конфигурация sing-box");
            return;
        }
        Intent permission = VpnService.prepare(getContext());
        if (permission != null) {
            call.setKeepAlive(true);
            startActivityForResult(call, permission, "vpnPermissionResult");
        } else {
            startEngine(call, config);
        }
    }

    @ActivityCallback
    private void vpnPermissionResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != android.app.Activity.RESULT_OK) {
            call.reject("Разрешение Android на VPN не выдано");
            return;
        }
        String config = call.getString("config");
        if (config == null) {
            call.reject("Конфигурация потеряна");
            return;
        }
        startEngine(call, config);
    }

    private void startEngine(PluginCall call, String config) {
        try {
            Intent intent = new Intent(getContext(), SingBoxVpnService.class);
            intent.setAction(SingBoxVpnService.ACTION_START);
            intent.putExtra(SingBoxVpnService.EXTRA_CONFIG, config);
            ContextCompat.startForegroundService(getContext(), intent);
            JSObject result = new JSObject();
            result.put("state", "STARTING");
            call.resolve(result);
        } catch (Exception e) {
            call.reject("Не удалось запустить sing-box: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void disconnect(PluginCall call) {
        try {
            Intent intent = new Intent(getContext(), SingBoxVpnService.class);
            intent.setAction(SingBoxVpnService.ACTION_STOP);
            getContext().startService(intent);
            JSObject result = new JSObject();
            result.put("state", "STOPPING");
            call.resolve(result);
        } catch (Exception e) {
            call.reject("Не удалось остановить sing-box: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void status(PluginCall call) {
        JSObject result = new JSObject();
        result.put("state", SingBoxVpnService.running ? "UP" : "DOWN");
        String error = SingBoxVpnService.lastError;
        if (error != null) result.put("error", error);
        call.resolve(result);
    }
}
