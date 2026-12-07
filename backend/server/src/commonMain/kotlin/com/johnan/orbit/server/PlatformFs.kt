package com.johnan.orbit.server

import com.johnan.orbit.server.pty.PtyProcess
import com.johnan.orbit.server.pty.PtySpawnSpec

expect fun getEnv(name: String): String?

expect fun getAllEnv(): Map<String, String>

expect fun fileExists(path: String): Boolean

expect fun isDirectory(path: String): Boolean

expect fun mkdirs(path: String): Boolean

expect fun chmod0700(path: String): Boolean

expect fun readTextOrNull(path: String): String?

expect fun writeText(
    path: String,
    content: String,
): Boolean

expect fun listSubdirectories(path: String): List<String>

expect fun listFiles(path: String): List<String>

expect fun currentTimeMillis(): Long

expect fun spawnPty(spec: PtySpawnSpec): PtyProcess
