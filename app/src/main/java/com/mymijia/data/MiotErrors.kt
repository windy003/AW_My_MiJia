package com.mymijia.data

import java.io.IOException
import java.util.concurrent.TimeoutException
import miwu.miot.exception.MiotAuthException
import miwu.miot.exception.MiotBusinessException
import miwu.miot.exception.MiotNetworkException
import retrofit2.HttpException

/**
 * 米家服务端在登录失效时并不总是返回 HTTP 401 / code 401：
 * 可能是 code 0 + message "SERVICETOKEN_EXPIRED"，也可能是 code 2/3，
 * 或者 HTTP 421/426。只认 401 会让 App 一直拿着一份死掉的 session。
 */
private val AUTH_HTTP_CODES = setOf(401, 403, 421, 426)

private val AUTH_BUSINESS_CODES = setOf(
    2, 3, 401, 421, 426, 1010, 70002, 70016, 81003, 87001,
)

private val AUTH_MESSAGE_HINTS = listOf(
    "servicetoken_expired",
    "invalid servicetoken",
    "auth err",
    "invalid signature",
    "token has expired",
)

private val VERIFICATION_CODES = setOf(81003, 87001)

fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }

/** 登录已失效：需要续期，续不上就必须重新扫码登录。 */
fun Throwable.isAuthFailure(): Boolean {
    if (isNetworkFailure()) return false
    return causes().any { error ->
        when (error) {
            is MiotAuthException -> true
            is MiotBusinessException -> error.code in AUTH_BUSINESS_CODES || error.hasAuthMessage()
            is HttpException -> error.code() in AUTH_HTTP_CODES
            else -> error.hasAuthMessage()
        }
    }
}

/** 网络问题：稍后重试即可，绝不能因此清掉登录态。 */
fun Throwable.isNetworkFailure(): Boolean = causes().any {
    it is MiotNetworkException || it is IOException || it is TimeoutException
}

/** 小米要求手机端安全验证。 */
fun Throwable.needsVerification(): Boolean = causes().any {
    it is MiotAuthException && it.message?.contains("verification", ignoreCase = true) == true ||
        it is MiotBusinessException && it.code in VERIFICATION_CODES
}

private fun Throwable.hasAuthMessage(): Boolean {
    val text = message?.lowercase() ?: return false
    return AUTH_MESSAGE_HINTS.any(text::contains)
}
