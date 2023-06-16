package kr.co.codecraft.wheelchair

import android.webkit.JavascriptInterface

interface WebInterfaceListener {
    fun startRecord(){}
}

class TetraInterfaceListener(val listener: WebInterfaceListener) {
    @JavascriptInterface
    fun startRecord(){
        listener.startRecord()
    }
}