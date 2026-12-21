package dev.bryandebaun.visomega.tv

import android.app.Activity
import android.os.Bundle
import android.service.dreams.DreamService

/** Android's name for a screensaver is a "dream". The system starts this when the TV is idle. */
class OmegaDream : DreamService() {
    private lateinit var scene: SceneView
    private lateinit var feed: HubFeed

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        scene = SceneView(this)
        feed = HubFeed(this) { scene.card = it }
        setContentView(scene)
    }

    // Only talks to the hub while the screensaver is actually showing.
    override fun onDreamingStarted() {
        super.onDreamingStarted()
        feed.start()
    }

    override fun onDreamingStopped() {
        feed.stop()
        super.onDreamingStopped()
    }
}

/** The same picture as the screensaver, opened like a normal app. */
class PreviewActivity : Activity() {
    private lateinit var feed: HubFeed

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scene = SceneView(this)
        feed = HubFeed(this, byHand = true) { scene.card = it }
        setContentView(scene)
    }

    override fun onStart() {
        super.onStart()
        feed.start()
    }

    override fun onStop() {
        feed.stop()
        super.onStop()
    }
}
