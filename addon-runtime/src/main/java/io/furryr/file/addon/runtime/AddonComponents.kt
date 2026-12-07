package io.furryr.file.addon.runtime

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ResultReceiver
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.util.WeakHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Live plugin activities must not retain classes across a generation transition. */
internal object AddonActivities {
    private val activities = WeakHashMap<Activity, String>()
    @Synchronized fun created(activity: Activity, owner: String) { activities[activity] = owner }
    @Synchronized fun destroyed(activity: Activity) { activities.remove(activity) }
    @Synchronized fun owners(): Set<String> = activities.values.toSet()
}

internal const val PRIVATE_SHUTDOWN = "io.furryr.file.addon.runtime.SHUTDOWN"
internal const val PRIVATE_SHUTDOWN_RECEIVER = "receiver"
internal const val PRIVATE_PROCESS_BINDER = "process"

/** A binder death acknowledgement proves the native-host process has actually exited. */
internal suspend fun stopPrivateAddonProcess(context: Context) {
    withTimeout(10_000) {
        suspendCancellableCoroutine<Unit> { continuation ->
            var token: IBinder? = null
            val death = IBinder.DeathRecipient {
                if (continuation.isActive) continuation.resume(Unit)
            }
            val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    val remote = resultData?.getBinder(PRIVATE_PROCESS_BINDER)
                    if (remote == null) {
                        if (continuation.isActive) continuation.resumeWithException(IllegalStateException("Private addon process did not acknowledge shutdown"))
                        return
                    }
                    token = remote
                    try {
                        remote.linkToDeath(death, 0)
                        if (!remote.isBinderAlive && continuation.isActive) continuation.resume(Unit)
                    } catch (_: android.os.RemoteException) {
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
            }
            continuation.invokeOnCancellation { token?.unlinkToDeath(death, 0) }
            try {
                context.startService(Intent().setClassName(context.packageName, "$PACKAGE.AddonPrivateProcessServiceStub")
                    .setAction(PRIVATE_SHUTDOWN).putExtra(PRIVATE_SHUTDOWN_RECEIVER, receiver))
                    ?: error("Cannot request private addon process shutdown")
            } catch (failure: Throwable) {
                failure.rethrowFatal()
                if (continuation.isActive) continuation.resumeWithException(failure)
            }
        }
    }
}
