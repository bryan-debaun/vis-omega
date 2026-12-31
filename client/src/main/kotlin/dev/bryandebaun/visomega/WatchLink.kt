package dev.bryandebaun.visomega

/** The paths the phone and the watch use to talk. Both manifests name them too. */
object WatchLink {
    /** The phone's data for the watch: a WatchPlan. It arrives later if the watch is away. */
    const val PLAN = "/plan"

    /** The phone's message when it was asked and has no plan to give, in words. */
    const val PROBLEM = "/plan/problem"

    /** The watch's message asking for today's plan. */
    const val REFRESH = "/refresh"
}
