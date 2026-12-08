package com.mymijia.data

import com.mymijia.model.ManualControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import miwu.miot.client.MiotClientSession
import miwu.miot.exception.MiotAuthException
import miwu.miot.exception.MiotBusinessException
import miwu.miot.impl.client.MiotClientSessionImpl
import miwu.miot.impl.provider.MiotLoginProviderImpl
import miwu.miot.model.MiotUser
import miwu.miot.provider.MiotLoginProvider

/**
 * Minimal Mi Home client: QR login, list the manual controls ("手动控制")
 * created in the Mi Home app and execute them.
 */
class MiHomeRepository(
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    private val loginProvider: MiotLoginProvider = MiotLoginProviderImpl(io)

    private val sessionLock = Any()
    private var session: MiotClientSession? = null
    private var sessionUserId: String? = null

    /** Serializes serviceToken renewals; several requests can hit 401 at once. */
    private val renewLock = Mutex()

    data class LoadResult(
        val user: MiotUser,
        val controls: List<ManualControl>,
        val homes: List<HomeRef>,
    )
    data class QrLogin(val content: String, val loginUrl: String)

    suspend fun generateLoginQrCode(): Result<QrLogin> = withContext(io) {
        loginProvider.generateLoginQrCode().mapCatching { response ->
            val qrCode = response.toQrCode()
                ?: throw IllegalStateException("invalid login qrcode response")
            QrLogin(qrCode.data, qrCode.loginUrl)
        }
    }

    suspend fun loginByQrCode(loginUrl: String): Result<MiotUser> =
        withContext(io) { loginProvider.loginByQrCode(loginUrl) }

    /**
     * Loads the manual controls.
     *
     * [cachedHomes] is the home list remembered from the previous run. When it
     * is available we skip the heavy `gethome` call and query scenes directly;
     * only if those homes turn out to be stale do we fall back to a full load.
     */
    suspend fun loadManualControls(
        user: MiotUser,
        cachedHomes: List<HomeRef>? = null,
    ): Result<LoadResult> = withContext(io) {
        try {
            Result.success(fetch(user, cachedHomes))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Only an expired service token is worth refreshing and retrying.
            if (!e.isAuthFailure()) return@withContext Result.failure(e)
            val renewal = renew(user)
            if (renewal.isFailure) {
                return@withContext Result.failure(renewal.exceptionOrNull()!!)
            }
            try {
                Result.success(fetch(renewal.getOrThrow(), cachedHomes))
            } catch (retry: CancellationException) {
                throw retry
            } catch (retry: Throwable) {
                Result.failure(retry)
            }
        }
    }

    /**
     * Runs one manual control. Returns the user that was used, refreshed when
     * the service token had expired, so the caller can persist it.
     */
    suspend fun runControl(user: MiotUser, control: ManualControl): Result<MiotUser> =
        withContext(io) {
            try {
                runScene(user, control)
                Result.success(user)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!e.isAuthFailure()) return@withContext Result.failure(e)
                val renewal = renew(user)
                if (renewal.isFailure) {
                    return@withContext Result.failure(renewal.exceptionOrNull()!!)
                }
                val refreshed = renewal.getOrThrow()
                try {
                    runScene(refreshed, control)
                    Result.success(refreshed)
                } catch (retry: CancellationException) {
                    throw retry
                } catch (retry: Throwable) {
                    Result.failure(retry)
                }
            }
        }

    private suspend fun runScene(user: MiotUser, control: ManualControl) {
        sessionFor(user).homeClient
            .runScene(control.homeId, control.ownerUid, control.scene)
            .getOrThrow()
    }

    /**
     * Exchanges the stored passToken for a fresh serviceToken.
     *
     * If Xiaomi rejects the passToken the session is dead and only a new QR
     * login can fix it, so the failure is reported as an auth error. Network
     * failures are passed through untouched: an offline watch must not lose
     * its login.
     */
    private suspend fun renew(user: MiotUser): Result<MiotUser> = renewLock.withLock {
        try {
            val refreshed = loginProvider.refreshServiceToken(user).getOrThrow()
            close()
            Result.success(refreshed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(if (e.isNetworkFailure()) e else MiotAuthException.tokenExpired(e))
        }
    }

    fun close() {
        synchronized(sessionLock) {
            session?.close()
            session = null
            sessionUserId = null
        }
    }

    private fun sessionFor(user: MiotUser): MiotClientSession = synchronized(sessionLock) {
        val cached = session
        if (cached != null && sessionUserId == user.userId) return cached
        cached?.close()
        MiotClientSessionImpl(user).also {
            session = it
            sessionUserId = user.userId
        }
    }

    private suspend fun fetch(user: MiotUser, cachedHomes: List<HomeRef>?): LoadResult {
        val client = sessionFor(user)

        if (!cachedHomes.isNullOrEmpty()) {
            val cached = fetchScenes(client, cachedHomes)
            if (!cached.staleHomes) {
                if (cached.successCount == 0) {
                    throw cached.error ?: IllegalStateException("no homes")
                }
                return LoadResult(user, cached.controls, cachedHomes)
            }
            // A remembered home no longer exists; fall back to a full load.
        }

        val homes = client.homeClient.getHomes().getOrThrow().result.homes
            .mapNotNull { home -> home.id.toLongOrNull()?.let { HomeRef(it, home.uid) } }
        val result = fetchScenes(client, homes)
        if (result.successCount == 0 && result.error != null) throw result.error as Throwable
        return LoadResult(user, result.controls, homes)
    }

    private data class SceneFetch(
        val controls: List<ManualControl>,
        val successCount: Int,
        val staleHomes: Boolean,
        val error: Throwable?,
    )

    /** Queries all homes in parallel instead of walking them one by one. */
    private suspend fun fetchScenes(
        client: MiotClientSession,
        homes: List<HomeRef>,
    ): SceneFetch = coroutineScope {
        val responses = homes.map { home ->
            async { home to client.homeClient.getScenes(home.homeId, home.ownerUid) }
        }.awaitAll()

        val seen = HashSet<String>()
        val controls = ArrayList<ManualControl>()
        var successCount = 0
        var staleHomes = false
        var lastError: Throwable? = null

        for ((home, result) in responses) {
            if (result.isSuccess) {
                successCount++
                result.getOrNull()?.result?.scenes.orEmpty().forEach { scene ->
                    if (seen.add(scene.sceneId)) {
                        controls.add(ManualControl(home.homeId, home.ownerUid, scene))
                    }
                }
            } else {
                val error = result.exceptionOrNull()
                lastError = error
                if (error != null && isStaleHomeFailure(error)) staleHomes = true
            }
        }
        SceneFetch(controls, successCount, staleHomes, lastError)
    }

    private fun isStaleHomeFailure(error: Throwable): Boolean =
        !error.isAuthFailure() && error.causes().any { it is MiotBusinessException }
}
