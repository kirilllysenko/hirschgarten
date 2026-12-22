package org.jetbrains.bazel.android

import com.android.tools.idea.projectsystem.ProjectSystemBuildManager
import com.android.tools.idea.projectsystem.ProjectSystemBuildManager.BuildListener
import com.android.tools.idea.projectsystem.ProjectSystemBuildManager.BuildMode
import com.android.tools.idea.projectsystem.ProjectSystemBuildManager.BuildResult
import com.android.tools.idea.projectsystem.ProjectSystemBuildManager.BuildStatus
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.ManagingFS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.bazel.commons.BazelStatus
import org.jetbrains.bazel.config.isBazelProject
import org.jetbrains.bazel.label.Label
import org.jetbrains.bazel.progress.ShowConsole
import org.jetbrains.bazel.progress.TaskConsole
import org.jetbrains.bazel.server.BazelServerFacade
import org.jetbrains.bazel.server.tasks.BuildTargetTask
import org.jetbrains.bazel.server.tasks.runBuildTargetTask
import org.jetbrains.bsp.protocol.CompileParams
import org.jetbrains.bsp.protocol.TaskId
import java.awt.event.HierarchyEvent
import java.util.concurrent.CopyOnWriteArrayList

internal class PreviewEditorListener : FileEditorManagerListener {
  override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
    val project = source.project
    if (file.extension != "kt" || !project.isBazelProject) return
    for (editor in source.getEditors(file).filterIsInstance<TextEditorWithPreview>()) {
      val panel = editor.previewEditor.component
      fun schedule() {
        if (panel.isShowing) project.service<BazelPreviewBuildManager>().compileProject()
      }
      panel.addHierarchyListener {
        if (it.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) schedule()
      }
      editor.textEditor.editor.document.addDocumentListener(
        object : DocumentListener {
          override fun documentChanged(event: DocumentEvent) = schedule()
        },
        editor,
      )
      schedule()
    }
  }
}

@Service(Service.Level.PROJECT)
internal class BazelPreviewBuildManager(private val project: Project, scope: CoroutineScope) : ProjectSystemBuildManager {
  private val listeners = CopyOnWriteArrayList<BuildListener>()
  @Volatile private var lastResult = BuildResult.createUnknownBuildResult()
  @Suppress("OVERRIDE_DEPRECATION")
  @Volatile override var isBuilding: Boolean = false
    private set

  private val queue = PreviewBuildQueue(scope) {
    val targets = withContext(Dispatchers.EDT) { visiblePreviews() }
    if (targets.isNotEmpty()) build(targets)
  }

  override fun compileProject() = queue.request()

  override fun getLastBuildResult(): BuildResult = lastResult

  override fun addBuildListener(parentDisposable: Disposable, buildListener: BuildListener) {
    listeners.add(buildListener)
    Disposer.register(parentDisposable) { listeners.remove(buildListener) }
  }

  private fun visiblePreviews(): Map<Document, Label> {
    if (project.isDisposed || !TrustedProjects.isProjectTrusted(project)) return emptyMap()
    return FileEditorManager.getInstance(project).selectedEditors.filterIsInstance<TextEditorWithPreview>().mapNotNull { editor ->
      val file = editor.file ?: return@mapNotNull null
      if (file.extension != "kt" || !editor.previewEditor.component.isShowing) return@mapNotNull null
      val document = editor.textEditor.editor.document
      val target = ModuleUtilCore.findModuleForFile(file, project)?.previewTarget() ?: return@mapNotNull null
      document to target.owner
    }.toMap()
  }

  private suspend fun build(targets: Map<Document, Label>) {
    val mode = BuildMode.COMPILE_OR_ASSEMBLE
    var status = BuildStatus.FAILED
    isBuilding = true
    try {
      listeners.forEach { it.buildStarted(mode) }
      val result = runBuildTargetTask(
        targets.values.distinct(),
        project,
        isDebug = false,
        buildTargetTask = PreviewLibraryBuild(targets.keys),
        customRedoAction = { compileProject() },
      )
      status = when (result) {
        BazelStatus.SUCCESS -> BuildStatus.SUCCESS
        BazelStatus.CANCEL -> BuildStatus.CANCELLED
        else -> BuildStatus.FAILED
      }
    }
    catch (e: CancellationException) {
      status = BuildStatus.CANCELLED
      throw e
    }
    finally {
      val result = BuildResult(mode, status)
      lastResult = result
      isBuilding = false
      listeners.forEach { it.beforeBuildCompleted(result) }
      listeners.forEach { it.buildCompleted(result) }
    }
  }
}

// Finish the current build even when more edits arrive. Only the latest pending edit matters.
internal class PreviewBuildQueue(scope: CoroutineScope, rebuild: suspend () -> Unit) {
  private val requests = Channel<Unit>(Channel.CONFLATED)

  init {
    @OptIn(FlowPreview::class)
    scope.launch {
      requests.receiveAsFlow().debounce(1000).collect {
        try {
          rebuild()
        }
        catch (e: CancellationException) {
          // Cancelling one build from the console must not stop the editor listener.
          currentCoroutineContext().ensureActive()
        }
        catch (e: Exception) {
          logger<PreviewBuildQueue>().warn("Could not refresh Bazel Compose preview", e)
        }
      }
    }
  }

  fun request() {
    requests.trySend(Unit)
  }
}

private class PreviewLibraryBuild(private val documents: Set<Document>) : BuildTargetTask {
  override val showConsole: ShowConsole = ShowConsole.ON_FAIL

  override suspend fun saveFiles() {
    withContext(Dispatchers.EDT) {
      val manager = FileDocumentManager.getInstance()
      for (document in documents) {
        if (manager.isDocumentUnsaved(document)) manager.saveDocument(document)
      }
    }
    ManagingFS.getInstance().flushPendingUpdatesOrNotify()
  }

  override suspend fun build(
    server: BazelServerFacade,
    targetIds: List<Label>,
    buildConsole: TaskConsole,
    taskId: TaskId,
    debugFlags: List<String>,
  ): BazelStatus = server.buildTargetCompile(CompileParams(taskId, targetIds, server.previewFlags())).statusCode
}
