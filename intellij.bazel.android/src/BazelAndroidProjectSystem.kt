package org.jetbrains.bazel.android

import com.android.tools.idea.project.DefaultProjectSystem
import com.android.tools.idea.projectsystem.AndroidModuleSystem
import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.projectsystem.AndroidProjectSystemProvider
import com.android.tools.idea.projectsystem.ProjectSystemBuildManager
import com.android.tools.idea.run.AndroidRunConfiguration
import com.android.tools.idea.run.ApkInfo
import com.android.tools.idea.run.ApkProvider
import com.android.tools.idea.run.ApkProvisionException
import com.android.tools.idea.run.ApplicationIdProvider
import com.android.tools.idea.util.findAndroidModule
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.bazel.config.isBazelProject
import org.jetbrains.bazel.label.Label
import org.jetbrains.bazel.label.ResolvedLabel
import org.jetbrains.bazel.label.SingleTarget
import org.jetbrains.bazel.sync.workspace.snapshot.workspaceSnapshotOrNull
import org.jetbrains.bazel.target.ModuleTargetService
import org.jetbrains.bazel.workspacemodel.entities.bazelModuleExtension
import org.jetbrains.bazel.workspacemodel.entities.targetKey
import java.nio.file.Path

internal class BazelAndroidProjectSystemProvider : AndroidProjectSystemProvider {
  override val id: String = "org.jetbrains.bazel.android"
  override fun isApplicable(project: Project): Boolean = project.isBazelProject
  override fun projectSystemFactory(project: Project): AndroidProjectSystem = BazelAndroidProjectSystem(DefaultProjectSystem(project))
}

// Keep the facet-backed source providers, class lookup, and rendering used by non-Gradle modules.
internal class BazelAndroidProjectSystem(private val base: AndroidProjectSystem) : AndroidProjectSystem by base {
  // IDEA checks the library module before asking us to build the debug APK.
  // Only preview-capable libraries have a debug host. Leave applications alone.
  override fun getModuleSystem(module: Module): AndroidModuleSystem {
    val system = base.getModuleSystem(module)
    return object : AndroidModuleSystem by system {
      override val isDebuggable: Boolean
        get() = system.isDebuggable || runReadAction { module.previewTarget() != null }
    }
  }

  override fun getBuildManager(): ProjectSystemBuildManager = base.project.service<BazelPreviewBuildManager>()

  override fun getApplicationIdProvider(runConfiguration: RunConfiguration): ApplicationIdProvider? {
    val preview = runConfiguration.previewTarget() ?: return base.getApplicationIdProvider(runConfiguration)
    return object : ApplicationIdProvider {
      override fun getPackageName(): String = preview.applicationId
      override fun getTestPackageName(): String? = null
    }
  }

  override fun getApkProvider(runConfiguration: RunConfiguration): ApkProvider? {
    val preview = runConfiguration.previewTarget() ?: return base.getApkProvider(runConfiguration)
    return ApkProvider {
      val apk = preview.apk.toFile()
      if (!apk.isFile) throw ApkProvisionException("Missing signed APK for ${preview.label} at $apk")
      listOf(ApkInfo(apk, preview.applicationId))
    }
  }
}

@ApiStatus.Internal
data class PreviewTarget(val owner: ResolvedLabel, val label: ResolvedLabel, val applicationId: String, val apk: Path) {
  companion object {
    private val namespacePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
    private val targetPattern = Regex("[A-Za-z0-9_.+-]+")

    // Keep the conventional sibling label for projects that supply their own host.
    fun from(owner: Label, namespace: String, bin: Path): PreviewTarget? {
      if (owner !is ResolvedLabel || !owner.isMainWorkspace || owner.target !is SingleTarget) return null
      if (!namespacePattern.matches(namespace) || !targetPattern.matches(owner.targetName)) return null
      if (owner.packagePath.pathSegments.any { it == ".." || it == "." || !targetPattern.matches(it) }) return null
      val name = owner.targetName.removeSuffix("_android") + "_preview"
      val label = owner.copy(target = SingleTarget(name))
      val apk = bin.resolve(owner.packagePath.toString()).resolve("$name.apk").normalize()
      if (!apk.startsWith(bin)) return null
      return PreviewTarget(owner, label, "$namespace.preview", apk)
    }
  }
}

internal fun RunConfiguration.previewTarget(): PreviewTarget? {
  if (this !is AndroidRunConfiguration || type.id != "ComposePreviewRunConfiguration" || !project.isBazelProject) return null
  return runReadAction { configurationModule.module?.previewTarget() }
}

// Android's default lookup takes the first implementing module. When Bazel also
// imports an APK transition, that can point at a stale JAR: a preview rebuild
// compiles the library directly into the ordinary bazel-bin configuration.
internal fun Module.previewAndroidModule(): Module? {
  val android = findAndroidModule() ?: return null
  val snapshot = project.workspaceSnapshotOrNull ?: return android
  val owner = android.findModuleEntity()?.bazelModuleExtension?.targetKey ?: return android
  val mnemonic = snapshot.bazelInfo.bazelBin.parent?.fileName?.toString() ?: return android
  if (snapshot.configurations[owner.configuration]?.summary?.mnemonic == mnemonic) return android
  return project.service<ModuleTargetService>().findLegacyModulesByLabel(label = owner.label).firstOrNull { candidate ->
    val key = candidate.findModuleEntity()?.bazelModuleExtension?.targetKey ?: return@firstOrNull false
    snapshot.configurations[key.configuration]?.summary?.mnemonic == mnemonic && AndroidFacet.getInstance(candidate) != null
  } ?: android
}

internal fun Module.previewTarget(): PreviewTarget? {
  val android = previewAndroidModule() ?: return null
  val facet = AndroidFacet.getInstance(android) ?: return null
  if (!facet.configuration.isLibraryProject) return null
  val namespace = facet.properties.CUSTOM_MANIFEST_PACKAGE ?: return null
  val owner = android.findModuleEntity()?.bazelModuleExtension?.targetKey?.label ?: return null
  val bin = project.workspaceSnapshotOrNull?.bazelInfo?.bazelBin ?: return null
  return PreviewTarget.from(owner, namespace, bin)
}
