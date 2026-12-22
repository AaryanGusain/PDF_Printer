package com.widgetpreneur.pdfprinter

import android.app.Application
import com.posthog.PostHog
import com.posthog.android.PostHogAndroid
import com.posthog.android.PostHogAndroidConfig

class PrinterApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.POSTHOG_TOKEN.isEmpty()) return
        val config = PostHogAndroidConfig(
            BuildConfig.POSTHOG_TOKEN, "https://us.i.posthog.com",
            captureApplicationLifecycleEvents = false, captureDeepLinks = false, captureScreenViews = false,
            capturePushNotificationSubscriptions = false, capturePushNotificationOpened = false,
        ).apply { sessionReplay = false }
        PostHogAndroid.setup(this, config)
    }
}

internal object Analytics {
    fun event(name: String, properties: Map<String, Any> = emptyMap()) {
        if (BuildConfig.POSTHOG_TOKEN.isNotEmpty()) {
            PostHog.capture("pdf_printer_$name", properties = properties + mapOf("build_type" to BuildConfig.BUILD_TYPE, "\$geoip_disable" to true))
        }
    }

    fun tap(screen: String, button: String) =
        event("button_clicked", mapOf("screen" to screen, "button" to button))
}
