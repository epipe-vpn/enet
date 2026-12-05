package net.enet.probe

import net.enet.probe.gen.bridge.Bridge

/** Thin Kotlin facade over the gomobile-generated bridge. */
object GoCheck {

    /**
     * Runs one proxied check through the Go/xray core.
     * Blocking; throws [Exception] when the target cannot be reached.
     */
    fun run(target: String): Long = Bridge.runCheck(target)
}
