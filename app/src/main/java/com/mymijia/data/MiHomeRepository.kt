package com.mymijia.data

import com.mymijia.model.ManualControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
            if (!isAuthFailure(e)) return@withContext Result.failure(e)
            val refreshed = loginProvider.refreshServiceToken(user).getOrNull()
                ?: return@withContext Result.failure(e)
            close()
            try {
                Result.success(fetch(refreshed, cachedHomes))
            } catch (retry: CancellationException) {
                throw retry
            } catch (retry: Throwable) {
                Result.failure(retry)
            }
        }
    }

    suspend fun runControl(user: MiotUser, control: ManualControl): Result<Unit> =
        withContext(io) {
            runCatching {
                sessionFor(user).homeClient
                    .runScene(control.homeId, control.ownerUid, control.scene)
                    .getOrThrow()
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

    private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }

    private fun isAuthFailure(error: Throwable?): Boolean = error?.causes()?.any {
        it is MiotAuthException || (it is MiotBusinessException && it.code == 401)
    } == true

    private fun isStaleHomeFailure(error: Throwable): Boolean = error.causes().any {
        it is MiotBusinessException && it.code != 401
    }
}
