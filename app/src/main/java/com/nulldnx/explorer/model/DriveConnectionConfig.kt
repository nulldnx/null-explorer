package com.nulldnx.explorer.model

import org.json.JSONObject

data class DriveConnectionConfig(
    val id: String,
    val accountEmail: String,
    val accessToken: String,
    val refreshToken: String = "",
    val name: String = ""
) {
    fun toJson(): String {
        val obj = JSONObject()
        obj.put("id", id)
        obj.put("accountEmail", accountEmail)
        obj.put("accessToken", accessToken)
        obj.put("refreshToken", refreshToken)
        obj.put("name", name)
        return obj.toString()
    }

    companion object {
        fun fromJson(jsonStr: String): DriveConnectionConfig {
            val obj = JSONObject(jsonStr)
            return DriveConnectionConfig(
                id = obj.optString("id"),
                accountEmail = obj.optString("accountEmail"),
                accessToken = obj.optString("accessToken"),
                refreshToken = obj.optString("refreshToken"),
                name = obj.optString("name")
            )
        }
    }
}
