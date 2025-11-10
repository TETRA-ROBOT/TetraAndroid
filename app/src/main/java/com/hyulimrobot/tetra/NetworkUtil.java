package com.hyulimrobot.tetra;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

/**
 * 디바이스 네트워크 유틸
 */
public class NetworkUtil {

    public static final int TYPE_WIFI = 1;
    public static final int TYPE_MOBILE = 2;
    public static final int TYPE_NOT_CONNECTED = 0;

    /**
     * 네트워크 상태 가져오기 (최신 방식 적용)
     * @param context Context
     * @return 네트워크 상태
     */
    public static int getConnectivityStatus(Context context) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return TYPE_NOT_CONNECTED;
        }

        Network network = cm.getActiveNetwork();
        if (network == null) {
            return TYPE_NOT_CONNECTED;
        }

        NetworkCapabilities capabilities = cm.getNetworkCapabilities(network);
        if (capabilities == null) {
            return TYPE_NOT_CONNECTED;
        }

        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            return TYPE_WIFI;
        } else if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            return TYPE_MOBILE;
        }

        return TYPE_NOT_CONNECTED;
    }
}
