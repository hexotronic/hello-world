package app.flowpilot.blocks.android

import android.app.role.RoleManager
import android.content.Context
import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import androidx.annotation.RequiresApi
import app.flowpilot.blocks.CallerVerification
import app.flowpilot.blocks.ScreenedCall
import app.flowpilot.blocks.ScreeningAction
import app.flowpilot.blocks.ScreeningHub
import app.flowpilot.blocks.ScreeningResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bound by Android for every incoming call while FlowPilot holds the call screening role
 * (RESEARCH §42). The call goes to a waiting Call screening fiber; without one, or without an
 * answer in time, it is allowed.
 */
@RequiresApi(Build.VERSION_CODES.N)
class FlowPilotScreeningService : CallScreeningService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onScreenCall(details: Call.Details) {
        val incoming = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || details.callDirection == Call.Details.DIRECTION_INCOMING
        if (!incoming) return
        val verification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) details.callerNumberVerificationStatus else 0
        val call = ScreenedCall(details.handle?.schemeSpecificPart, CallerVerification.of(verification))
        if (!ScreeningHub.shared.offer(call)) {
            respond(details, ScreeningResponse.ALLOW)
            return
        }
        scope.launch {
            val answer = withTimeoutOrNull(ScreeningHub.RESPONSE_MILLIS) { call.awaitResponse() }
            // too late: the fiber's answer no longer counts
            call.respond(ScreeningResponse.ALLOW)
            respond(details, answer ?: ScreeningResponse.ALLOW)
        }
    }

    private fun respond(details: Call.Details, answer: ScreeningResponse) {
        val builder = CallResponse.Builder()
        when (answer.action) {
            ScreeningAction.ALLOW -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setSilenceCall(answer.silence)
            ScreeningAction.BLOCK -> builder.setDisallowCall(true).setSkipNotification(true)
            ScreeningAction.REJECT -> builder.setDisallowCall(true).setRejectCall(true)
        }
        runCatching { respondToCall(details, builder.build()) }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** True if FlowPilot holds the call screening role; null before Android 10. */
        fun roleHeld(context: Context): Boolean? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            val roles = context.getSystemService(RoleManager::class.java) ?: return null
            return roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && roles.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        }
    }
}
