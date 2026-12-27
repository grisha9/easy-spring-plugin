/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.action

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DbConnection
import com.explyt.spring.data.db.DbConnectionStateService
import com.intellij.execution.ExecutionException
import com.intellij.execution.Executor
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.SimpleJavaParameters
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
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
import com.jetbrains.rd.generator.nova.GenerationSpec.Companion.nullIfEmpty
import ru.rzn.gmyasoedov.easy.db.JdbcMain
import java.util.concurrent.Callable
import javax.swing.Icon

/**
 * Runs [sql] with [JdbcMain] as an external java process and shows its output in the Run tool window.
 * The process uses the project JDK; the connection driver jar is added to the classpath,
 * the connection parameters are passed via environment variables, [sql] is passed via the [PROPERTY_SQL] system property.
 *
 * [connectionName] is requested on every run, so the action may be cached while another connection is selected.
 */
class RunDbProcessAction(
    private val project: Project,
    private val sql: String,
    private val connectionName: () -> String?
) : DumbAwareAction(message("explyt.spring.db.connection.run"), null, AllIcons.Actions.Execute) {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val connection = connectionName()?.let { DbConnectionStateService.getInstance(project).getConnection(it) }
        if (connection == null) {
            Messages.showErrorDialog(
                project,
                message("explyt.spring.db.script.connection.not.selected"),
                message("explyt.spring.db.connection.run")
            )
            return
        }
        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val javaParameters = try {
                createJavaParameters(connection)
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
        javaParameters.workingDirectory = connection.dbWorkDirectory?.nullIfEmpty() ?: project.basePath
        javaParameters.classPath.add(PathUtil.getJarPathForClass(JdbcMain::class.java))
        javaParameters.vmParametersList.addProperty(PROPERTY_SQL, sql)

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
            val profile = DbProcessRunProfile(connection.name ?: JdbcMain::class.java.simpleName, javaParameters)
            ExecutionEnvironmentBuilder.create(project, DefaultRunExecutor.getRunExecutorInstance(), profile)
                .buildAndExecute()
        } catch (e: ExecutionException) {
            LOG.warn(e)
            Messages.showErrorDialog(project, e.message, message("explyt.spring.db.connection.run"))
        }
    }

    private fun showError(errorMessage: String?) {
        ApplicationManager.getApplication().invokeLater({
            Messages.showErrorDialog(project, errorMessage, message("explyt.spring.db.connection.run"))
        }, ModalityState.nonModal(), project.disposed)
    }

    private class DbProcessRunProfile(
        private val name: String,
        private val javaParameters: SimpleJavaParameters
    ) : RunProfile {
        override fun getName() = name

        override fun getIcon(): Icon = AllIcons.Actions.Execute

        override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
            object : CommandLineState(environment) {
                override fun startProcess(): ProcessHandler =
                    KillableColoredProcessHandler(javaParameters.toCommandLine())
                        .also { ProcessTerminatedListener.attach(it) }
            }
    }

    private companion object {
        const val ENV_URL = "easy.spring.db.url"
        const val ENV_USER = "easy.spring.db.user"
        const val ENV_PASSWORD = "easy.spring.db.password"
        const val PROPERTY_SQL = "easy.spring.db.sql"

        val LOG = logger<RunDbProcessAction>()
    }
}
