/** SDK levels shared by all Android modules (decision E7 in ARCHITECTURE.md). */
object FlowPilotSdk {
    const val COMPILE = 37
    /** Minor API level: Compose 1.13 requires compiling against 37.1 or later. */
    const val COMPILE_MINOR = 2
    const val TARGET = 37
    const val MIN = 26
}
