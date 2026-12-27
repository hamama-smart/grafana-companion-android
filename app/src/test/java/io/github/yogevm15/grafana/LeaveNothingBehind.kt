package io.github.yogevm15.grafana

import org.junit.rules.ExternalResource
import org.robolectric.shadows.ShadowLooper

/**
 * Goes around the rule of a screen: `@get:Rule(order = 0)`, with the screen's own as order 1. Taking a screen down can send
 * something more to the main thread. It would be lost with the thread's queue, and Compose, which goes on waiting for it, would
 * show nothing new in any test after this one.
 */
class LeaveNothingBehind : ExternalResource() {
    override fun after() = ShadowLooper.idleMainLooper()
}
