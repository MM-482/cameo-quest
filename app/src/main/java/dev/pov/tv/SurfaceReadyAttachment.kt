package dev.pov.tv

/**
 * Waits for a usable incoming video target without detaching the outgoing target early.
 * All calls and observer callbacks belong to the UI thread. Session and request identities
 * fence stale callbacks, including callbacks already queued when an observer closes.
 */
internal class SurfaceReadyAttachment<Session : Any, Target : Any>(
    private val currentSession: () -> Session?,
    private val isReady: (Target) -> Boolean,
    private val observeReadiness: (Target, () -> Unit) -> (() -> Unit),
    private val attach: (Session, Target) -> Unit,
    private val keepObservingAfterAttach: Boolean = false,
    private val observeSurfaceLoss: (Target, () -> Unit) -> (() -> Unit) = { _, _ -> ({}) },
    private val onSurfaceLost: (Session, Target) -> Unit = { _, _ -> },
) {
    private class Request<S : Any, T : Any>(val session: S, val target: T) {
        var closeObserver: (() -> Unit)? = null
        var attached = false
        var waitingForReadiness = false

        fun close() {
            val observer = closeObserver
            closeObserver = null
            observer?.invoke()
        }
    }

    private var pending: Request<Session, Target>? = null
    private var committed: Request<Session, Target>? = null

    fun request(session: Session, target: Target) {
        if (currentSession() !== session) return
        val existing = pending?.takeIf { it.session === session && it.target === target }
            ?: committed?.takeIf { it.session === session && it.target === target }
        if (existing != null) {
            attempt(existing)
            return
        }
        if (committed?.let { it.session !== session } == true) cancelAll()
        val replaced = pending
        pending = null
        replaced?.close()
        if (!keepObservingAfterAttach && isReady(target)) {
            attach(session, target)
            return
        }
        val request = Request(session, target)
        pending = request
        val closeReady = observeReadiness(target) {
            request.waitingForReadiness = false
            attempt(request)
        }
        val closeLoss = if (keepObservingAfterAttach && isTracked(request)) observeSurfaceLoss(target) {
            lose(request, waitForReadiness = true)
        } else ({})
        val close = { closeReady(); closeLoss() }
        // A readiness source may call back synchronously during registration.
        if (isTracked(request)) request.closeObserver = close else close()
        attempt(request)
    }

    /** Native output may be lost while the target's own holder remains usable. */
    fun reportOutputLoss(session: Session, target: Target) {
        val request = committed ?: return
        if (request.session === session && request.target === target) lose(request, waitForReadiness = false)
    }

    fun cancel(target: Target) {
        pending?.takeIf { it.target === target }?.let {
            pending = null
            it.close()
            committed?.let(::attempt)
            return
        }
        committed?.takeIf { it.target === target }?.let {
            committed = null
            it.close()
        }
    }

    fun cancelAll() {
        val previousPending = pending
        val previousCommitted = committed
        pending = null
        committed = null
        previousPending?.close()
        previousCommitted?.close()
    }

    private fun isTracked(request: Request<Session, Target>) = pending === request || committed === request

    private fun isCurrent(request: Request<Session, Target>): Boolean {
        if (!isTracked(request)) return false
        if (currentSession() === request.session) return true
        cancelAll()
        return false
    }

    private fun lose(request: Request<Session, Target>, waitForReadiness: Boolean) {
        if (committed !== request || !isCurrent(request) || !request.attached) return
        request.attached = false
        request.waitingForReadiness = true
        onSurfaceLost(request.session, request.target)
        if (!waitForReadiness) {
            // The native callback was posted after destruction. Reuse the current
            // holder if the normal geometry and visibility checks still pass.
            request.waitingForReadiness = false
            attempt(request)
        }
    }

    private fun attempt(request: Request<Session, Target>) {
        if (!isCurrent(request)) return
        // A committed holder can still report loss during a handoff. Its replacement
        // can attach only once the incoming request has been canceled.
        if (committed === request && pending != null) return
        if (request.attached || request.waitingForReadiness) return
        if (!isReady(request.target)) return
        request.attached = true
        if (pending === request) {
            pending = null
            val previous = committed
            committed = request.takeIf { keepObservingAfterAttach }
            previous?.close()
            if (!keepObservingAfterAttach) request.close()
        }
        attach(request.session, request.target)
    }
}
