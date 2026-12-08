package com.vivekkaushik.wrtpulse

import android.app.Application
import android.content.res.Configuration
import com.vivekkaushik.wrtpulse.text.TextDates

/**
 * The process's first code. Its one job so far: dates in stores, workers and the widget are
 * written in the language the strings are shown in (#18), which can change while the process
 * lives (the phone's language, or the app's own in Android 13+'s settings).
 */
class WrtPulseApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        TextDates.follow(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        TextDates.follow(this)
    }
}
