package app.zigs.android

import org.json.JSONArray
import org.json.JSONObject

internal class EngineError(message: String) : IllegalStateException(message)

internal object RustEngine {
    init {
        System.loadLibrary("zigs_android")
    }

    private external fun dispatch(method: ByteArray, arguments: ByteArray): ByteArray

    fun call(method: String, vararg args: Any?): String {
        val arguments = JSONArray(args.asList()).toString()
        val response = JSONObject(dispatch(method.encodeToByteArray(), arguments.encodeToByteArray())
            .decodeToString(throwOnInvalidSequence = true))
        if (response.has("err")) throw EngineError(response.getString("err"))
        return response.getString("ok")
    }

    fun document(method: String, vararg args: Any?): JSONObject = JSONObject(call(method, *args))
}
