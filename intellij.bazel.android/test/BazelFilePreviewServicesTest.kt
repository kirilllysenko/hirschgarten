package org.jetbrains.bazel.android

import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.rendering.tokens.DefaultBuildSystemFilePreviewServices
import com.intellij.openapi.module.Module
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.vfs.VirtualFile
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

class BazelFilePreviewServicesTest {
  @Test
  fun `Android can find the project service in the packaged module`() {
    val descriptor = checkNotNull(javaClass.getResourceAsStream("/intellij.bazel.android.xml")).use { JDOMUtil.load(it) }
    val extensions = descriptor.getChildren("extensions").single { it.getAttributeValue("defaultExtensionNs") == "com.android.tools.idea" }
    extensions.getChildren("rendering.tokens.buildSystemFilePreviewServices").single()
      .getAttributeValue("implementation") shouldBe BazelFilePreviewServices::class.java.name
  }

  @Test
  fun `exactly one service matches at each stage of editor creation`() {
    val other = mock(AndroidProjectSystem::class.java)
    val bazel = BazelAndroidProjectSystem(other)
    val adapter = BazelFilePreviewServices()
    val android = DefaultBuildSystemFilePreviewServices()
    val services = listOf(adapter, android)

    adapter.isApplicable(other) shouldBe false
    services.single { it.isApplicable(bazel) } shouldBe adapter

    val target = adapter.buildTargets.from(mock(Module::class.java), mock(VirtualFile::class.java))
    services.single { it.isApplicable(target) } shouldBe android
  }
}
