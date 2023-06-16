package kr.co.codecraft.wheelchair;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;


/**
 * 디바이스 네트워크 유틸
 */
public class NetworkUtil {


    public static int TYPE_WIFI = 1;            // Wi-Fi
    public static int TYPE_MOBILE = 2;          // Mobile
    public static int TYPE_NOT_CONNECTED = 0;   // 연결안됨


    /**
     * 네트워크 상태 가져오기
     * @param context Context
     * @return 네트워크 상태
     */
    public static int getConnectivityStatus(Context context) {
        ConnectivityManager cm = (ConnectivityManager) context
                .getSystemService(Context.CONNECTIVITY_SERVICE);

        NetworkInfo activeNetwork = cm.getActiveNetworkInfo();
        if (null != activeNetwork) {
            if(activeNetwork.getType() == ConnectivityManager.TYPE_WIFI)
                return TYPE_WIFI;

            if(activeNetwork.getType() == ConnectivityManager.TYPE_MOBILE)
                return TYPE_MOBILE;
        }
        return TYPE_NOT_CONNECTED;
    }


}
