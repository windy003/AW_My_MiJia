package com.mymijia.data

import com.mymijia.model.ManualControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import miwu.miot.client.MiotClientSession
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

    data class LoadResult(val user: MiotUser, val controls: List<ManualControl>)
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

    suspend fun loadManualControls(user: MiotUser): Result<LoadResult> = withContext(io) {
        try {
            Result.success(LoadResult(user, fetchControls(user)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // The service token may have expired. Refresh it once and retry.
            val refreshed = loginProvider.refreshServiceToken(user).getOrNull()
                ?: return@withContext Result.failure(e)
            close()
            try {
                Result.success(LoadResult(refreshed, fetchControls(refreshed)))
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

    private suspend fun fetchControls(user: MiotUser): List<ManualControl> {
        val client = sessionFor(user)
        val homes = client.homeClient.getHomes().getOrThrow().result.homes

        val seen = HashSet<String>()
        val controls = ArrayList<ManualControl>()
        var successCount = 0
        var lastError: Throwable? = null

        for (home in homes) {
            val homeId = home.id.toLongOrNull() ?: continue
            val scenesResult = client.homeClient.getScenes(home)
            if (scenesResult.isSuccess) {
                successCount++
                scenesResult.getOrNull()?.result?.scenes.orEmpty().forEach { scene ->
                    if (seen.add(scene.sceneId)) {
                        controls.add(ManualControl(homeId, home.uid, scene))
                    }
                }
            } else {
                lastError = scenesResult.exceptionOrNull()
            }
        }

        // If every home failed, surface the error instead of an empty list.
        if (successCount == 0 && lastError != null) {
            throw lastError as Throwable
        }
        return controls
    }
}
