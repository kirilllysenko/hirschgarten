package org.jetbrains.bazel.android

import com.intellij.execution.BeforeRunTask
import com.intellij.openapi.util.Key
import io.kotest.matchers.shouldBe
import org.jetbrains.bazel.label.Label
import org.junit.jupiter.api.Test
import java.nio.file.Path

class BazelPreviewTest {
  private val bin = Path.of("out", "bin")
  private val namespace = "example.design"

  @Test
  fun `preview uses the signed apk under Bazel's configured output directory`() {
    val target = PreviewTarget.from(Label.parse("//ui/widgets:controls_android"), namespace, bin)!!
    target.label shouldBe Label.parse("//ui/widgets:controls_preview")
    target.applicationId shouldBe "example.design.preview"
    target.apk shouldBe bin.resolve("ui/widgets/controls_preview.apk")
  }

  @Test
  fun `ordinary Android library names and root packages work`() {
    val target = PreviewTarget.from(Label.parse("//:buttons"), namespace, bin)!!
    target.label shouldBe Label.parse("//:buttons_preview")
    target.apk shouldBe bin.resolve("buttons_preview.apk")
  }

  @Test
  fun `unresolved external and wildcard labels cannot launch a workspace APK`() {
    for (owner in listOf(":relative", "@third_party//:library", "//ui:all", "//ui/...")) {
      PreviewTarget.from(Label.parse(owner), namespace, bin) shouldBe null
    }
    PreviewTarget.from(Label.synthetic("missing"), namespace, bin) shouldBe null
    PreviewTarget.from(Label.parse("//ui:controls_android"), "", bin) shouldBe null
  }

  private class Step(name: String) : BeforeRunTask<Step>(Key.create(name))

  @Test
  fun `reruns replace Gradle once and keep other steps`() {
    val userTask = Step("user-defined")
    val first = previewTasks(listOf(Step("Android.Gradle.BeforeRunTask"), userTask))
    val second = previewTasks(first)
    second.map { it.providerId.toString() } shouldBe listOf("Bazel.BuildComposePreview", "user-defined")
    second.first().isEnabled shouldBe true
    second.last() shouldBe userTask
  }

  @Test
  fun `configurations without a Gradle task still build the APK`() {
    val task = previewTasks(emptyList()).single()
    task.providerId.toString() shouldBe "Bazel.BuildComposePreview"
    task.isEnabled shouldBe true
  }
}
