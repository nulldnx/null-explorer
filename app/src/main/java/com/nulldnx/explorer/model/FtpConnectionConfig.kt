package com.nulldnx.explorer.model

import org.json.JSONObject

data class FtpConnectionConfig(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 21,
    val user: String = "",
    val password: String = "",
    val isPassive: Boolean = true
) {
    fun toJson(): String {
        val obj = JSONObject()
        obj.put("id", id)
        obj.put("name", name)
        obj.put("host", host)
        obj.put("port", port)
        obj.put("user", user)
        obj.put("password", password)
        obj.put("isPassive", isPassive)
        return obj.toString()
    }

    companion object {
        fun fromJson(jsonStr: String): FtpConnectionConfig {
            val obj = JSONObject(jsonStr)
            return FtpConnectionConfig(
                id = obj.optString("id"),
                name = obj.optString("name"),
                host = obj.optString("host"),
                port = obj.optInt("port", 21),
                user = obj.optString("user"),
                password = obj.optString("password"),
                isPassive = obj.optBoolean("isPassive", true)
            )
        }
    }
}
