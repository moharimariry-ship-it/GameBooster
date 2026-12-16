package com.example.gamebooster

import kotlin.system.exitProcess

class UserService : IUserService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun exit() {
        destroy()
    }

    override fun exec(command: String): String {
        return try {
            val p = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val out = p.inputStream.bufferedReader().readText()
            val code = p.waitFor()
            "$code\n$out"
        } catch (e: Exception) {
            "-1\n${e.message}"
        }
    }
}
