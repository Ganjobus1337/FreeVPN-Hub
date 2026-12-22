package app.freevpnhub.wireguard;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import androidx.activity.result.ActivityResult;
import com.wireguard.android.backend.BackendException;
import com.wireguard.android.backend.GoBackend;
import com.wireguard.android.backend.Statistics;
import com.wireguard.android.backend.Tunnel;
import com.wireguard.config.Config;
import com.wireguard.crypto.Key;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@CapacitorPlugin(name = "WireGuard")
public class WireGuardPlugin extends Plugin {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static volatile GoBackend backend;
    private static final Tunnel TUNNEL = new Tunnel() {
        @Override public String getName() { return "freevpnhub"; }
        @Override public void onStateChange(State newState) { }
    };

    private static synchronized GoBackend backend(android.content.Context context) {
        if (backend == null) backend = new GoBackend(context.getApplicationContext());
        return backend;
    }

    @PluginMethod
    public void connect(PluginCall call) {
        String configText = call.getString("config");
        if (configText == null || !configText.contains("[Interface]") || !configText.contains("[Peer]")) {
            call.reject("Вставь полный WireGuard-конфиг из VPNBook (.conf).");
            return;
        }
        try {
            Config.parse(new ByteArrayInputStream(configText.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            call.reject("Конфигурация WireGuard повреждена: " + e.getMessage());
            return;
        }
        Intent prepare = VpnService.prepare(getContext());
        if (prepare != null) {
            call.setKeepAlive(true);
            startActivityForResult(call, prepare, "vpnPermissionResult");
            return;
        }
        connectWithConfig(call, configText);
    }

    @ActivityCallback
    private void vpnPermissionResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != Activity.RESULT_OK) {
            call.reject("Разрешение Android на VPN-подключение не выдано.", "VPN_PERMISSION_DENIED");
            return;
        }
        String configText = call.getString("config");
        if (configText == null) {
            call.reject("Конфигурация потеряна. Вставь её ещё раз.");
            return;
        }
        connectWithConfig(call, configText);
    }

    private void connectWithConfig(PluginCall call, String configText) {
        call.setKeepAlive(true);
        EXECUTOR.execute(() -> {
            try {
                Config config = Config.parse(new ByteArrayInputStream(configText.getBytes(StandardCharsets.UTF_8)));
                Tunnel.State state = backend(getContext()).setState(TUNNEL, Tunnel.State.UP, config);
                JSObject result = new JSObject();
                result.put("state", state == Tunnel.State.UP ? "UP" : "DOWN");
                addStatistics(result);
                call.resolve(result);
            } catch (BackendException e) {
                call.reject("Не удалось запустить VPN: " + e.getReason().toString(), "WIREGUARD_BACKEND_ERROR", e);
            } catch (Exception e) {
                call.reject("Ошибка VPN-туннеля: " + (e.getMessage() == null ? e.toString() : e.getMessage()), "WIREGUARD_ERROR", e);
            }
        });
    }

    @PluginMethod
    public void disconnect(PluginCall call) {
        EXECUTOR.execute(() -> {
            try {
                GoBackend current = backend;
                if (current != null) current.setState(TUNNEL, Tunnel.State.DOWN, null);
                JSObject result = new JSObject();
                result.put("state", "DOWN");
                call.resolve(result);
            } catch (Exception e) {
                call.reject("Не удалось отключить VPN: " + e.getMessage(), "WIREGUARD_DISCONNECT_ERROR", e);
            }
        });
    }

    @PluginMethod
    public void status(PluginCall call) {
        try {
            GoBackend current = backend;
            boolean up = current != null && current.getState(TUNNEL) == Tunnel.State.UP;
            JSObject result = new JSObject();
            result.put("state", up ? "UP" : "DOWN");
            if (up) addStatistics(result);
            call.resolve(result);
        } catch (Exception e) {
            call.reject("Не удалось получить состояние VPN: " + e.getMessage(), "WIREGUARD_STATUS_ERROR", e);
        }
    }

    private void addStatistics(JSObject result) throws Exception {
        GoBackend current = backend;
        if (current == null) return;
        Statistics stats = current.getStatistics(TUNNEL);
        long handshake = 0;
        for (Key key : stats.peers()) {
            Statistics.PeerStats peer = stats.peer(key);
            if (peer != null) handshake = Math.max(handshake, peer.latestHandshakeEpochMillis());
        }
        result.put("latestHandshake", handshake);
        result.put("rxBytes", stats.totalRx());
        result.put("txBytes", stats.totalTx());
    }
}