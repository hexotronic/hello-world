package app.flowpilot.blocks

import app.flowpilot.engine.PermissionSpec
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** STIR/SHAKEN verification of a caller (Connection.VERIFICATION_STATUS_*). */
enum class CallerVerification(val id: String, val label: String, val code: Int) {
    NOT_VERIFIED("not_verified", "Not verified", 0),
    PASSED("passed", "Passed", 1),
    FAILED("failed", "Failed", 2),
    ;

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: NOT_VERIFIED
        fun byId(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** What Call screening response does with the call. */
enum class ScreeningAction(val id: String, val label: String) {
    ALLOW("allow", "Allow"),
    BLOCK("block", "Block"),
    REJECT("reject", "Reject"),
    ;

    companion object {
        fun byId(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** The answer to a screened call; [silence] only counts for allowed calls. */
data class ScreeningResponse(val action: ScreeningAction, val silence: Boolean) {
    companion object {
        val ALLOW = ScreeningResponse(ScreeningAction.ALLOW, silence = false)
    }
}

/** An incoming call waiting for its screening response. */
class ScreenedCall(val number: String?, val verification: CallerVerification) {
    internal val response = CompletableDeferred<ScreeningResponse>()

    /** The response, once a fiber gave it. */
    suspend fun awaitResponse(): ScreeningResponse = response.await()

    fun respond(answer: ScreeningResponse): Boolean = response.complete(answer)
}

/**
 * Hands incoming calls from the screening service to fibers waiting in Call screening, and
 * their answers back (RESEARCH §42). A call goes to the oldest matching fiber; without one it is
 * allowed at once.
 */
class ScreeningHub {
    private class Waiter(val accepts: (ScreenedCall) -> Boolean, val call: CompletableDeferred<ScreenedCall>)

    private val waiters = CopyOnWriteArrayList<Waiter>()
    private val held = ConcurrentHashMap<String, ScreenedCall>()

    fun waiting(): Int = waiters.size

    /** Suspends until a call [accepts] took arrived. */
    suspend fun await(accepts: (ScreenedCall) -> Boolean): ScreenedCall {
        val waiter = Waiter(accepts, CompletableDeferred())
        waiters += waiter
        try {
            return waiter.call.await()
        } finally {
            waiters -= waiter
        }
    }

    /** Offers an incoming call; false if no fiber took it (the service allows it then). */
    fun offer(call: ScreenedCall): Boolean {
        for (w in waiters) {
            if (w.accepts(call) && w.call.complete(call)) return true
        }
        return false
    }

    /** Keeps [call] for the response block of the fiber [fiberUri]. */
    fun hold(fiberUri: String, call: ScreenedCall) {
        held[fiberUri] = call
    }

    /** Answers the call held for [fiberUri]; false if there is none (or it was answered already). */
    fun respond(fiberUri: String, response: ScreeningResponse): Boolean = held.remove(fiberUri)?.respond(response) == true

    companion object {
        val shared = ScreeningHub()

        /** How long the service waits for a response before allowing the call; Android allows 5 s. */
        const val RESPONSE_MILLIS = 4_500L
    }
}

object ScreeningPermissions {
    /** Stands for the call screening role (RoleManager.ROLE_CALL_SCREENING), granted in the role dialog. */
    const val ROLE = "android.app.role.CALL_SCREENING"

    internal val role = PermissionSpec(ROLE, "screen calls (call screening app)")
}
