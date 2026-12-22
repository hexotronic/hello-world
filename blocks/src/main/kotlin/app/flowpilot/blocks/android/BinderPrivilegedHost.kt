package app.flowpilot.blocks.android

import android.os.IBinder
import android.os.Parcel
import app.flowpilot.blocks.PrivilegedBtOp
import app.flowpilot.blocks.PrivilegedHost
import app.flowpilot.blocks.PrivilegedSysOp
import app.flowpilot.blocks.ShellResult
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Calls to a [PrivilegedService] in another process, however it was started. */
abstract class BinderPrivilegedHost : PrivilegedHost {
    /** The service's binder; fails with a BlockFailure if there is none. */
    protected abstract suspend fun service(): IBinder

    /** The service died during a call. */
    protected abstract fun lost()

    private suspend fun <T> transact(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T {
        val target = service()
        return withContext(Dispatchers.IO) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(PrivilegedProtocol.DESCRIPTOR)
                write(data)
                if (!target.transact(code, data, reply, 0)) throw BlockFailure("Privileged service refused the call")
                read(reply)
            } catch (e: android.os.RemoteException) {
                lost()
                throw BlockFailure("Privileged service stopped", "RemoteException", e)
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }

    override suspend fun exec(command: List<String>, directory: String?): ShellResult = transact(
        PrivilegedProtocol.EXEC,
        { p ->
            p.writeStringArray(command.toTypedArray())
            p.writeString(directory)
        },
        { r -> ShellResult(r.readInt(), r.readString().orEmpty(), r.readString().orEmpty()) },
    )

    override suspend fun bluetooth(op: PrivilegedBtOp, profile: Int, address: String?, flag: Boolean): Boolean = transact(
        PrivilegedProtocol.BLUETOOTH,
        { p ->
            p.writeInt(op.code)
            p.writeInt(profile)
            p.writeString(address)
            p.writeInt(if (flag) 1 else 0)
        },
        { r ->
            when (r.readInt()) {
                1 -> true
                0 -> false
                else -> throw BlockFailure(r.readString() ?: "Privileged Bluetooth call failed", "SecurityException")
            }
        },
    )

    override suspend fun system(op: PrivilegedSysOp, arg: String, flag: Int) {
        systemResult(op, arg, flag)
    }

    override suspend fun systemResult(op: PrivilegedSysOp, arg: String, flag: Int): String? = transact(
        PrivilegedProtocol.SYSTEM,
        { p ->
            p.writeInt(op.code)
            p.writeString(arg)
            p.writeInt(flag)
        },
        { r ->
            if (r.readInt() != 1) throw BlockFailure(r.readString() ?: "Privileged call failed", "SecurityException")
            // services of protocol 5+ add the call's answer
            if (r.dataAvail() > 0) r.readString() else null
        },
    )
}
