package miwu.miot.model.login

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import miwu.miot.exception.MiotAuthException

@Serializable
data class Location(
    @SerialName("code") val code: Int,
    @SerialName("qs") val qs: String? = "",
    @SerialName("sid") val sid: String? = "",
    @SerialName("_sign") val sign: String? = "",
    @SerialName("callback") val callback: String? = "",
    @SerialName("location") val location: String = "",
    @SerialName("ssecurity") val ssecurity: String = ""
) {
    /**
     * Xiaomi answers a rejected passToken with a non-zero [code] and no
     * usable location/ssecurity. Mapping that to [MiotAuthException] lets the
     * app distinguish "session expired" from a network or parse failure.
     */
    fun getOrThrowAuthException(): Location {
        val exception = when (code) {
            0 -> null
            20003 -> MiotAuthException("Invalid UserName")
            22009 -> MiotAuthException("Package Name Denied Exception")
            70002, 70016 -> MiotAuthException.invalidCredentials()
            81003, 87001 -> MiotAuthException.needVerification()
            1010 -> MiotAuthException.tokenExpired()
            else -> MiotAuthException("serviceLogin failed with code $code")
        }
        if (exception != null) throw exception
        return this
    }
}
