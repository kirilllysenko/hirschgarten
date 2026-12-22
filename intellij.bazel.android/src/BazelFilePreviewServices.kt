package org.jetbrains.bazel.android

import com.android.tools.idea.project.DefaultProjectSystem
import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.rendering.BuildTargetReference
import com.android.tools.idea.rendering.tokens.BuildSystemFilePreviewServices
import com.android.tools.idea.rendering.tokens.DefaultBuildSystemFilePreviewServices
import com.android.tools.idea.rendering.tokens.DefaultBuildTargetReference
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile

/**
 * Android resolves preview services twice. The project lookup needs an explicit
 * match for our wrapper. The resulting facet-backed target already has a handler
 * in Android, and matching it twice would make the target lookup ambiguous.
 */
internal class BazelFilePreviewServices(
  private val android: DefaultBuildSystemFilePreviewServices = DefaultBuildSystemFilePreviewServices(),
  private val androidModule: (Module) -> Module? = { module -> runReadAction { module.previewAndroidModule() } },
) : BuildSystemFilePreviewServices<DefaultProjectSystem, DefaultBuildTargetReference> by android {
  override fun isApplicable(projectSystem: AndroidProjectSystem): Boolean = projectSystem is BazelAndroidProjectSystem
  override fun isApplicable(buildTargetReference: BuildTargetReference): Boolean = false

  override val buildTargets = object : BuildSystemFilePreviewServices.BuildTargets {
    override fun from(module: Module, targetFile: VirtualFile): BuildTargetReference =
      android.buildTargets.from(androidModule(module) ?: module, targetFile)
  }
}
