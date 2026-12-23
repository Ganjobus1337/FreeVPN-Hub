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

@CapacitorPlugin(name = "Xray")
public class XrayPlugin extends Plugin {
    @PluginMethod
    public void connect(PluginCall call) {
        String config = call.getString("config");
        if (config == null || config.trim().isEmpty()) {
            call.reject("Не передана конфигурация Xray");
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
            Intent intent = new Intent(getContext(), XrayVpnService.class);
            intent.setAction(XrayVpnService.ACTION_START);
            intent.putExtra(XrayVpnService.EXTRA_CONFIG, config);
            ContextCompat.startForegroundService(getContext(), intent);
            JSObject result = new JSObject();
            result.put("state", "STARTING");
            call.resolve(result);
        } catch (Exception e) {
            call.reject("Не удалось запустить Xray: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void disconnect(PluginCall call) {
        try {
            Intent intent = new Intent(getContext(), XrayVpnService.class);
            intent.setAction(XrayVpnService.ACTION_STOP);
            getContext().startService(intent);
            JSObject result = new JSObject();
            result.put("state", "STOPPING");
            call.resolve(result);
        } catch (Exception e) {
            call.reject("Не удалось остановить Xray: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void status(PluginCall call) {
        JSObject result = new JSObject();
        result.put("state", XrayVpnService.running ? "UP" : "DOWN");
        String error = XrayVpnService.lastError;
        if (error != null) result.put("error", error);
        call.resolve(result);
    }
}
