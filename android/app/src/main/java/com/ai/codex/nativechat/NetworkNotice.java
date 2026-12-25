package com.ai.codex.nativechat;

import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.TextView;

/** Reports the system's default network only. It never interrupts or resends a turn. */
final class NetworkNotice extends TextView {
    private enum Status { UNKNOWN, ONLINE, OFFLINE, PORTAL, UNVERIFIED, CONNECTED }

    private final ChatStyle ui;
    private final ConnectivityManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable hide = () -> setVisibility(GONE);
    private ConnectivityManager.NetworkCallback listener;
    private Network active;
    private Status pending = Status.UNKNOWN;
    private boolean warning;

    NetworkNotice(ChatStyle ui) {
        super(ui.activity);
        this.ui = ui;
        manager = getContext().getSystemService(ConnectivityManager.class);
        setVisibility(GONE);
        setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        setGravity(Gravity.CENTER);
        setTextSize(13);
        ui.pad(this, 12, 5, 12, 5);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (manager == null || listener != null) return;
        listener = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                if (listener != this) return;
                active = network;
                // Android delivers the capabilities of the new default network next.
                schedule(Status.UNKNOWN);
            }

            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                if (listener == this && network.equals(active)) schedule(classify(caps));
            }

            @Override public void onLost(Network network) {
                if (listener != this || !network.equals(active)) return;
                active = null;
                schedule(Status.OFFLINE);
            }
        };
        try {
            manager.registerDefaultNetworkCallback(listener, main);
            // No callback is delivered on registration if the phone is already offline.
            active = manager.getActiveNetwork();
            schedule(active == null ? Status.OFFLINE : classify(manager.getNetworkCapabilities(active)));
        } catch (RuntimeException unavailable) {
            stopListening();
        }
    }

    private static Status classify(NetworkCapabilities caps) {
        if (caps == null) return Status.UNKNOWN;
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) return Status.PORTAL;
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return Status.ONLINE;
        // VPN and local-only networks may work without Android's public internet check.
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return Status.CONNECTED;
        return Status.UNVERIFIED;
    }

    private void schedule(Status next) {
        if (pending == next) return;
        pending = next;
        main.removeCallbacksAndMessages(null);
        main.postDelayed(this::display, next == Status.UNVERIFIED ? 4000 : 1200);
    }

    private void display() {
        boolean recovered = warning && (pending == Status.ONLINE || pending == Status.CONNECTED);
        warning = pending == Status.OFFLINE || pending == Status.PORTAL || pending == Status.UNVERIFIED;
        if (!warning && !recovered) { setVisibility(GONE); return; }
        setTextColor(recovered ? ui.accent : pending == Status.OFFLINE ? ui.danger : ui.ink);
        setBackgroundColor(recovered ? ui.tint : ui.surface);
        setText(switch (pending) {
            case OFFLINE -> "网络已断开，在线请求可能暂停";
            case PORTAL -> "当前网络需要登录，请先完成认证";
            case UNVERIFIED -> "系统暂未验证外网连接";
            case CONNECTED -> "设备已重新连接网络";
            default -> "网络已恢复";
        });
        setVisibility(VISIBLE);
        if (recovered) main.postDelayed(hide, 3000);
    }

    private void stopListening() {
        var previous = listener;
        listener = null;
        if (previous != null) {
            try { manager.unregisterNetworkCallback(previous); }
            catch (RuntimeException ignored) { }
        }
        main.removeCallbacksAndMessages(null);
        active = null;
        pending = Status.UNKNOWN;
        warning = false;
        setVisibility(GONE);
    }

    @Override protected void onDetachedFromWindow() {
        stopListening();
        super.onDetachedFromWindow();
    }
}
