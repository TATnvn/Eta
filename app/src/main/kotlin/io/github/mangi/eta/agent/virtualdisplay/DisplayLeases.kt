package io.github.mangi.eta.agent.virtualdisplay

/** A local launch holds a transient reservation until the canvas snapshot is published. */
internal class DisplayLeases {
    companion object { val shared = DisplayLeases() }
    private val screens = mutableSetOf<String>()
    private val packages = mutableMapOf<String, String>()
    @Synchronized fun screen(owner: String, limit: Int): Boolean =
        owner in screens || (screens.size < limit && screens.add(owner))
    @Synchronized fun reserve(owner: String, pkg: String): Boolean = packages.getOrPut(pkg) { owner } == owner
    @Synchronized fun releaseScreen(owner: String) { screens.remove(owner) }
    @Synchronized fun release(owner: String) {
        screens.remove(owner)
        packages.values.removeAll { it == owner }
    }
}
