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
    val common = mock(Module::class.java)
    val transitioned = mock(Module::class.java)
    val implementation = mock(Module::class.java)
    val adapter = BazelFilePreviewServices { if (it == common || it == transitioned) implementation else null }
    val android = DefaultBuildSystemFilePreviewServices()
    val services = listOf(adapter, android)

    adapter.isApplicable(other) shouldBe false
    services.single { it.isApplicable(bazel) } shouldBe adapter

    val file = mock(VirtualFile::class.java)
    val target = adapter.buildTargets.from(common, file)
    target.module shouldBe implementation
    adapter.buildTargets.from(transitioned, file).module shouldBe implementation
    adapter.buildTargets.from(implementation, file).module shouldBe implementation
    services.single { it.isApplicable(target) } shouldBe android
  }
}
