package com.modlab.sandbox.engine.sandbox.stub

import android.app.Service
import android.content.Intent
import android.os.IBinder

open class StubService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    class P0 : StubService()
    class P1 : StubService()
    class P2 : StubService()
    class P3 : StubService()
    class P4 : StubService()
    class P5 : StubService()
    class P6 : StubService()
    class P7 : StubService()
    class P8 : StubService()
    class P9 : StubService()
    class P10 : StubService()
    class P11 : StubService()
    class P12 : StubService()
    class P13 : StubService()
    class P14 : StubService()
    class P15 : StubService()
}
