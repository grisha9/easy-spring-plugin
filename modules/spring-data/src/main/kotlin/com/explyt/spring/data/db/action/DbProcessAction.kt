/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.action

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DB
import com.explyt.spring.data.db.DbConnection
import com.explyt.spring.data.db.DbConnectionStateService
import com.explyt.spring.data.db.EASY_SPRING
import com.intellij.execution.ExecutionException
import com.intellij.execution.Executor
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.SimpleJavaParameters
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.*
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdkType
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.ProjectScope
import com.intellij.util.PathUtil
import ru.rzn.gmyasoedov.easy.db.JdbcMain
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import javax.swing.Icon

/**
 * Runs [operation] with [JdbcMain] as an external java process and shows its output in the Run tool window.
 * The process uses the project JDK; the connection driver jar is added to the classpath,
 * the connection parameters and the operation are passed via environment variables.
 */
abstract class DbProcessAction(
    protected val project: Project,
    private val title: String,
    icon: Icon,
    private val operation: String
) : DumbAwareAction(title, null, icon) {

    /**
     * Adds operation specific parameters. Called on a pooled thread.
     * @throws ExecutionException if the process cannot be started; its message is shown to the user.
     */
    protected abstract fun configure(connection: DbConnection, javaParameters: SimpleJavaParameters)

    /** Called on a background thread after the process has finished successfully. */
    protected open fun onSuccess(connection: DbConnection) = Unit

    protected fun runProcess(connection: DbConnection) {
        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val javaParameters = try {
                createJavaParameters(connection).also { configure(connection, it) }
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: ExecutionException) {
                showError(e.message)
                return@executeOnPooledThread
            }
            application.invokeLater({ execute(connection, javaParameters) }, ModalityState.nonModal(), project.disposed)
        }
    }

    /** Must not be called on EDT: it accesses indexes and the password storage. */
    private fun createJavaParameters(connection: DbConnection): SimpleJavaParameters {
        val sdk = ProjectRootManager.getInstance(project).projectSdk
            ?.takeIf { it.sdkType is JavaSdkType }
            ?: throw ExecutionException(message("explyt.spring.db.run.no.jdk"))

        val javaParameters = SimpleJavaParameters()
        javaParameters.jdk = sdk
        javaParameters.mainClass = JdbcMain::class.java.name
        javaParameters.workingDirectory = connection.dbWorkDirectory?.takeIf { it.isNotEmpty() } ?: project.basePath
        javaParameters.classPath.add(PathUtil.getJarPathForClass(JdbcMain::class.java))

        val driverClass = connection.driverClassName?.trim().orEmpty()
        if (driverClass.isNotEmpty()) {
            val driverJarPath = findDriverJarPath(driverClass)
                ?: throw ExecutionException(message("explyt.spring.db.run.driver.not.found", driverClass))
            javaParameters.classPath.add(driverJarPath)
        }

        val password = DbConnectionStateService.getInstance(project).getPassword(connection) ?: ""
        javaParameters.env = mapOf(
            ENV_URL to connection.url.orEmpty(),
            ENV_USER to connection.username.orEmpty(),
            ENV_PASSWORD to password,
            ENV_OPERATION to operation,
        )
        return javaParameters
    }

    /** Returns the local path of the library jar which contains [driverClass]. */
    private fun findDriverJarPath(driverClass: String): String? =
        ReadAction.nonBlocking(Callable {
            val psiClass = JavaPsiFacade.getInstance(project)
                .findClass(driverClass, ProjectScope.getLibrariesScope(project))
            val classFile = psiClass?.containingFile?.virtualFile
            classFile?.let { JarFileSystem.getInstance().getLocalByEntry(it) }?.path
        })
            .inSmartMode(project)
            .expireWith(project)
            .executeSynchronously()

    private fun execute(connection: DbConnection, javaParameters: SimpleJavaParameters) {
        try {
            val name = connection.name ?: JdbcMain::class.java.simpleName
            val profile = DbProcessRunProfile(name, javaParameters) { onSuccess(connection) }
            ExecutionEnvironmentBuilder.create(project, DefaultRunExecutor.getRunExecutorInstance(), profile)
                .buildAndExecute()
        } catch (e: ExecutionException) {
            LOG.warn(e)
            Messages.showErrorDialog(project, e.message, title)
        }
    }

    /** `<project root>/.easy-spring/db/<connectionName>`, or null if the project has no root directory. */
    protected fun getResultDirectory(connection: DbConnection): Path? {
        val projectRoot = project.basePath ?: return null
        val directoryName = connection.name?.replace(ILLEGAL_FILE_NAME_CHARS, "_") ?: return null
        return Path.of(projectRoot, EASY_SPRING, DB, directoryName)
    }

    /** Makes the process write its result to [getResultDirectory] instead of the console. */
    protected fun addResultDirectory(connection: DbConnection, javaParameters: SimpleJavaParameters) {
        val path = getResultDirectory(connection) ?: return
        try {
            Files.createDirectories(path)
        } catch (e: IOException) {
            throw ExecutionException(
                message("explyt.spring.db.schemas.directory.error", e.message ?: e.javaClass.simpleName), e
            )
        }
        javaParameters.env = javaParameters.env + (ENV_RESULT_DIR to path.toString())
    }

    protected fun showError(errorMessage: String?) {
        ApplicationManager.getApplication().invokeLater({
            Messages.showErrorDialog(project, errorMessage, title)
        }, ModalityState.nonModal(), project.disposed)
    }

    private class DbProcessRunProfile(
        private val name: String,
        private val javaParameters: SimpleJavaParameters,
        private val onSuccess: () -> Unit
    ) : RunProfile {
        override fun getName() = name

        override fun getIcon(): Icon = AllIcons.Actions.Execute

        override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
            object : CommandLineState(environment) {
                override fun startProcess(): ProcessHandler {
                    val processHandler = KillableColoredProcessHandler(javaParameters.toCommandLine())
                    ProcessTerminatedListener.attach(processHandler)
                    processHandler.addProcessListener(object : ProcessListener {
                        override fun processTerminated(event: ProcessEvent) {
                            if (event.exitCode != 0) return
                            ApplicationManager.getApplication().executeOnPooledThread { onSuccess() }
                        }
                    })
                    return processHandler
                }
            }
    }

    protected companion object {
        const val ENV_SCHEMA = "easy.spring.db.schema"

        private const val ENV_URL = "easy.spring.db.url"
        private const val ENV_USER = "easy.spring.db.user"
        private const val ENV_PASSWORD = "easy.spring.db.password"
        private const val ENV_OPERATION = "easy.spring.db.operation"
        private const val ENV_RESULT_DIR = "easy.spring.db.result.dir"

        private val LOG = logger<DbProcessAction>()
    }
}
