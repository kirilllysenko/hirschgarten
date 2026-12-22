package org.jetbrains.bazel.android

import com.android.tools.idea.run.DefaultStudioProgramRunner
import com.intellij.execution.BeforeRunTask
import com.intellij.execution.BeforeRunTaskProvider
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.util.Key
import kotlinx.coroutines.runBlocking
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.bazel.commons.BazelStatus
import org.jetbrains.bazel.server.tasks.runBuildTargetTask

internal fun isPreviewExecutor(id: String): Boolean = id == DefaultRunExecutor.EXECUTOR_ID || id == DefaultDebugExecutor.EXECUTOR_ID

private val BUILD_PREVIEW = Key.create<BazelPreviewBuildProvider.Task>("Bazel.BuildComposePreview")

// Both the gutter and the design surface create Android's own temporary configuration.
// Intercept it before Android schedules its Gradle task, including configurations saved on an earlier run.
internal class BazelPreviewRunner : ProgramRunner<RunnerSettings> {
  override fun getRunnerId(): String = "BazelComposePreview"

  override fun canRun(executorId: String, profile: RunProfile): Boolean =
    isPreviewExecutor(executorId) && profile is RunConfiguration && profile.previewTarget() != null

  override fun execute(environment: ExecutionEnvironment) {
    val configuration = environment.runProfile as RunConfiguration
    if (!TrustedProjects.isProjectTrusted(environment.project)) throw ExecutionException("Bazel requires a trusted project")
    if (configuration.previewTarget() == null) throw ExecutionException("Sync the Bazel Android library before running its preview")
    configuration.beforeRunTasks = previewTasks(configuration.beforeRunTasks)
    DefaultStudioProgramRunner().execute(environment)
  }
}

@ApiStatus.Internal
fun previewTasks(tasks: List<BeforeRunTask<*>>): List<BeforeRunTask<*>> {
  fun isBuild(task: BeforeRunTask<*>) =
    task.providerId == BUILD_PREVIEW || task.providerId.toString() == "Android.Gradle.BeforeRunTask"

  val index = tasks.indexOfFirst(::isBuild).takeIf { it >= 0 } ?: tasks.size
  val result = tasks.filterNotTo(mutableListOf(), ::isBuild)
  result.add(index, BazelPreviewBuildProvider.Task().apply { isEnabled = true })
  return result
}

internal class BazelPreviewBuildProvider : BeforeRunTaskProvider<BazelPreviewBuildProvider.Task>() {
  class Task : BeforeRunTask<Task>(BUILD_PREVIEW)

  override fun getId(): Key<Task> = BUILD_PREVIEW
  override fun getName(): String = "Build Compose preview APK with Bazel"
  override fun createTask(runConfiguration: RunConfiguration): Task? = runConfiguration.previewTarget()?.let { Task() }

  override fun executeTask(
    context: DataContext,
    configuration: RunConfiguration,
    environment: ExecutionEnvironment,
    task: Task,
  ): Boolean {
    if (!TrustedProjects.isProjectTrusted(configuration.project)) return false
    val preview = configuration.previewTarget() ?: return false
    return runBlocking {
      runBuildTargetTask(
        listOf(preview.label),
        configuration.project,
        isDebug = environment.executor.id == DefaultDebugExecutor.EXECUTOR_ID,
        buildTargetTask = PreviewApkBuild(preview),
      )
    } == BazelStatus.SUCCESS
  }
}
