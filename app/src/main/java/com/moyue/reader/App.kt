package com.moyue.reader

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.moyue.reader.data.Store
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.util.concurrent.atomic.AtomicBoolean

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        Store.init(this)
        applyAppTheme(Store.settings().appThemeMode)
    }

    companion object {
        lateinit var instance: App
            private set

        private val pdfBoxReady = AtomicBoolean(false)

        fun ensurePdfBox() {
            if (pdfBoxReady.compareAndSet(false, true)) {
                runCatching { PDFBoxResourceLoader.init(instance) }
            }
        }

        fun applyAppTheme(mode: String) {
            val nightMode = when (mode) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            AppCompatDelegate.setDefaultNightMode(nightMode)
        }
    }
}
