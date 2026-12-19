package com.nemesis.internet;

import android.content.Context;
import android.content.SharedPreferences;

public final class Settings {
    private Settings() {}
    public static SharedPreferences get(Context context) {
        return context.getSharedPreferences("internet_link", Context.MODE_PRIVATE);
    }
    public static final String ENABLED = "enabled";
    public static final String AUTO_CAR = "auto_car_bluetooth";
    public static final String HOST = "phone_ip";
    public static final String PEER = "head_unit_ip";
    public static final String REQUIRE_AA = "require_aa";
    public static final String PORTS = "projection_ports";
}
