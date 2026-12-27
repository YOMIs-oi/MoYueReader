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

        @Volatile
        private var pdfBoxReady = false
        private val pdfBoxLock = Any()

        fun ensurePdfBox() {
            if (pdfBoxReady) return
            synchronized(pdfBoxLock) {
                if (pdfBoxReady) return
                val ok = runCatching {
                    PDFBoxResourceLoader.init(instance)
                    true
                }.getOrDefault(false)
                if (ok) pdfBoxReady = true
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
