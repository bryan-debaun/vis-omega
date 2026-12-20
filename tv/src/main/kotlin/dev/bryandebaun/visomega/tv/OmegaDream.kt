package dev.bryandebaun.visomega.tv

import android.app.Activity
import android.os.Bundle
import android.service.dreams.DreamService

/** Android's name for a screensaver is a "dream". The system starts this when the TV is idle. */
class OmegaDream : DreamService() {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        setContentView(SceneView(this))
    }
}

class PreviewActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(SceneView(this))
    }
}
