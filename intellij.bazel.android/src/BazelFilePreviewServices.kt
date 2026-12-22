package org.jetbrains.bazel.android

import com.android.tools.idea.project.DefaultProjectSystem
import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.rendering.BuildTargetReference
import com.android.tools.idea.rendering.tokens.BuildSystemFilePreviewServices
import com.android.tools.idea.rendering.tokens.DefaultBuildSystemFilePreviewServices
import com.android.tools.idea.rendering.tokens.DefaultBuildTargetReference

/**
 * Android resolves preview services twice. The project lookup needs an explicit
 * match for our wrapper. The resulting facet-backed target already has a handler
 * in Android, and matching it twice would make the target lookup ambiguous.
 */
internal class BazelFilePreviewServices :
  BuildSystemFilePreviewServices<DefaultProjectSystem, DefaultBuildTargetReference> by DefaultBuildSystemFilePreviewServices() {
  override fun isApplicable(projectSystem: AndroidProjectSystem): Boolean = projectSystem is BazelAndroidProjectSystem
  override fun isApplicable(buildTargetReference: BuildTargetReference): Boolean = false
}
