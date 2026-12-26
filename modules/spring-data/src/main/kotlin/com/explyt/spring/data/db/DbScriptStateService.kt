/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.intellij.openapi.components.*
import com.intellij.openapi.project.Project
import java.nio.file.Files
import java.nio.file.Path

/**
 * Stores the connection selected for each DB script (script path -> connection id)
 * in `<project root>/.easy-spring/script-connection.xml`.
 */
@Service(Service.Level.PROJECT)
// The storage path is relative to the .idea directory
@State(name = "Easy.Db.Scripts", storages = [Storage("../$EASY_SPRING/$DB/script-connection.xml")])
class DbScriptStateService : SimplePersistentStateComponent<DbScriptsState>(DbScriptsState()) {

    @Synchronized
    fun getConnectionId(scriptPath: String): String? = state.connections[scriptPath]

    @Synchronized
    fun setConnectionId(scriptPath: String, connectionId: String) {
        state.connections = (state.connections + (scriptPath to connectionId)).toMutableMap()
    }

    /**
     * Removes entries of deleted scripts and of connections which are not in [connectionIds].
     * Must not be called on EDT: it checks files on disk.
     */
    fun removeStaleEntries(connectionIds: Set<String>) {
        // Files are checked without the lock, so EDT never waits for the disk
        val entries = synchronized(this) { state.connections.toMap() }
        val stale = entries.filter { (path, id) -> id !in connectionIds || !Files.exists(Path.of(path)) }
        if (stale.isEmpty()) return
        synchronized(this) {
            // An entry changed in the meantime is kept
            state.connections = state.connections.filterTo(mutableMapOf()) { (path, id) -> stale[path] != id }
        }
    }

    companion object {
        fun getInstance(project: Project): DbScriptStateService = project.service()
    }
}

/** Change [connections] only by assigning a new map, so the modification is detected and saved to disk. */
class DbScriptsState : BaseState() {
    var connections by map<String, String>()
}
