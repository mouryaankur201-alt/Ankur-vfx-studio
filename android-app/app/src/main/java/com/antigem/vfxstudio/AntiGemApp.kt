package com.antigem.vfxstudio

import android.app.Application
import android.webkit.CookieManager

class AntiGemApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Ensure persistent cookie storage is initialized early for Flow/Vids WebView.
        CookieManager.getInstance().setAcceptCookie(true)
    }
}
