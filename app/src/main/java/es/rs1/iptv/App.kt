package es.rs1.iptv

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
        Repo.init(this)
    }
}
