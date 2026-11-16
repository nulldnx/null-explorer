package com.nulldnx.explorer.model

import org.json.JSONObject

data class SmbConnectionConfig(
    val id: String,
    val name: String,
    val host: String,
    val share: String,
    val port: Int = 445,
    val domain: String = "",
    val user: String = "",
    val password: String = "",
    val isGuest: Boolean = false
) {
    fun toJson(): String {
        val obj = JSONObject()
        obj.put("id", id)
        obj.put("name", name)
        obj.put("host", host)
        obj.put("share", share)
        obj.put("port", port)
        obj.put("domain", domain)
        obj.put("user", user)
        obj.put("password", password)
        obj.put("isGuest", isGuest)
        return obj.toString()
    }

    companion object {
        fun fromJson(jsonStr: String): SmbConnectionConfig {
            val obj = JSONObject(jsonStr)
            return SmbConnectionConfig(
                id = obj.optString("id"),
                name = obj.optString("name"),
                host = obj.optString("host"),
                share = obj.optString("share"),
                port = obj.optInt("port", 445),
                domain = obj.optString("domain"),
                user = obj.optString("user"),
                password = obj.optString("password"),
                isGuest = obj.optBoolean("isGuest", false)
            )
        }
    }
}
