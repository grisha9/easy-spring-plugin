/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.components.*
import com.intellij.openapi.project.Project

/**
 * Project-level storage of DB connections: `.idea/easy.db.xml`.
 * Passwords are not written to the XML file — they are kept in the IDE [PasswordSafe].
 */
@Service(Service.Level.APP)
@State(name = "Easy.Db.Connections", storages = [Storage("easy.db.xml")])
class DbConnectionStateService : SimplePersistentStateComponent<DbConnectionsState>(DbConnectionsState()) {

    val connections: List<DbConnection>
        get() = state.connections.toList()

    /**
     * Adds a new connection. Connection name must be unique.
     * Must not be called on EDT: [PasswordSafe] access may be slow.
     * @return false if the connection was not added because its name is not unique.
     */
    fun addConnection(connection: DbConnection, password: String): Boolean {
        val id = connection.id ?: return false
        synchronized(this) {
            if (!isNameUnique(connection.name, id)) return false
            state.connections = (state.connections + connection).toMutableList()
        }
        PasswordSafe.instance[credentialAttributes(id)] = Credentials(connection.username, password)
        return true
    }

    /**
     * Replaces the stored connection with the same id. Connection name must be unique.
     * Must not be called on EDT: [PasswordSafe] access may be slow.
     * @return false if the connection was not found or its new name is not unique.
     */
    fun updateConnection(connection: DbConnection, password: String): Boolean {
        val id = connection.id ?: return false
        synchronized(this) {
            val index = state.connections.indexOfFirst { it.id == id }
            if (index < 0 || !isNameUnique(connection.name, id)) return false
            state.connections = state.connections.toMutableList().also { it[index] = connection }
        }
        PasswordSafe.instance[credentialAttributes(id)] = Credentials(connection.username, password)
        return true
    }

    /**
     * Removes the connection with the same id and its password.
     * Must not be called on EDT: [PasswordSafe] access may be slow.
     */
    fun removeConnection(connection: DbConnection) {
        val id = connection.id ?: return
        synchronized(this) {
            state.connections = state.connections.filterTo(mutableListOf()) { it.id != id }
        }
        PasswordSafe.instance[credentialAttributes(id)] = null
    }

    /** Returns the stored connection settings by its unique name. */
    fun getConnection(name: String): DbConnection? =
        state.connections.firstOrNull { it.name == name }


    private fun isNameUnique(name: String?, connectionId: String): Boolean =
        state.connections.none { it.id != connectionId && it.name == name }

    /** Must not be called on EDT: [PasswordSafe] access may be slow. */
    fun getPassword(connection: DbConnection): String? {
        val id = connection.id ?: return null
        return PasswordSafe.instance.getPassword(credentialAttributes(id))
    }

    private fun credentialAttributes(connectionId: String) =
        CredentialAttributes(generateServiceName("easy-spring-db", connectionId))

    companion object {
        fun getInstance(project: Project): DbConnectionStateService = project.service()
    }
}

/**
 * Change [connections] only by assigning a new list: the property setter increments the modification count,
 * so the state is saved to disk. Mutating the list in place may not be detected.
 */
class DbConnectionsState : BaseState() {
    var connections by list<DbConnection>()
}

class DbConnection : BaseState() {
    var id by string()
    var name by string()
    var url by string()
    var username by string()
    var driverClassName by string()
    var dbWorkDirectory by string()
}
