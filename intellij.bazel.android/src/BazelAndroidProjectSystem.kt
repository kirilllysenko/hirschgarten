package org.jetbrains.bazel.android

import com.android.tools.idea.project.DefaultProjectSystem
import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.projectsystem.AndroidProjectSystemProvider
import com.android.tools.idea.run.AndroidRunConfiguration
import com.android.tools.idea.run.ApkInfo
import com.android.tools.idea.run.ApkProvider
import com.android.tools.idea.run.ApkProvisionException
import com.android.tools.idea.run.ApplicationIdProvider
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.bazel.config.isBazelProject
import org.jetbrains.bazel.label.Label
import org.jetbrains.bazel.label.ResolvedLabel
import org.jetbrains.bazel.label.SingleTarget
import org.jetbrains.bazel.sync.workspace.snapshot.workspaceSnapshotOrNull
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
data class PreviewTarget(val label: ResolvedLabel, val applicationId: String, val apk: Path) {
  companion object {
    // The host is a sibling android_binary. No parsing of IDEA's hashed module names.
    fun from(owner: Label, namespace: String, bin: Path): PreviewTarget? {
      if (owner !is ResolvedLabel || !owner.isMainWorkspace || owner.target !is SingleTarget || namespace.isBlank()) return null
      val name = owner.targetName.removeSuffix("_android") + "_preview"
      val label = owner.copy(target = SingleTarget(name))
      val apk = bin.resolve(owner.packagePath.toString()).resolve("$name.apk").normalize()
      if (!apk.startsWith(bin)) return null
      return PreviewTarget(label, "$namespace.preview", apk)
    }
  }
}

internal fun RunConfiguration.previewTarget(): PreviewTarget? {
  if (this !is AndroidRunConfiguration || type.id != "ComposePreviewRunConfiguration" || !project.isBazelProject) return null
  return runReadAction {
    val module = configurationModule.module ?: return@runReadAction null
    val facet = AndroidFacet.getInstance(module) ?: return@runReadAction null
    if (!facet.configuration.isLibraryProject) return@runReadAction null
    val namespace = facet.properties.CUSTOM_MANIFEST_PACKAGE ?: return@runReadAction null
    val owner = module.findModuleEntity()?.bazelModuleExtension?.targetKey?.label ?: return@runReadAction null
    val bin = project.workspaceSnapshotOrNull?.bazelInfo?.bazelBin ?: return@runReadAction null
    PreviewTarget.from(owner, namespace, bin)
  }
}
