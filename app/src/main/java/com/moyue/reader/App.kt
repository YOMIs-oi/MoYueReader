package com.moyue.reader

import android.app.Application
import com.moyue.reader.data.Store
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.util.concurrent.atomic.AtomicBoolean

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        Store.init(this)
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
    }
}
