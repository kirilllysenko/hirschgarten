package org.jetbrains.bazel.android

import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.executors.DefaultRunExecutor
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.jetbrains.bazel.label.Label
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class PreviewApkBuildTest {
  @Test
  fun `the runner accepts Run and Debug only`() {
    isPreviewExecutor(DefaultRunExecutor.EXECUTOR_ID) shouldBe true
    isPreviewExecutor(DefaultDebugExecutor.EXECUTOR_ID) shouldBe true
    isPreviewExecutor("Profile") shouldBe false
  }

  @Test
  fun `the generated package reuses private library sources without changing the checkout`(@TempDir workspace: Path) {
    val pkg = Files.createDirectories(workspace.resolve("ui"))
    val file = pkg.resolve("BUILD.bazel")
    val original = """kt_android_library(name = "card_android", srcs = ["Card.kt"])"""
    file.writeText(original)
    pkg.resolve("Card.kt").writeText("class Card")
    val preview = PreviewTarget.from(Label.parse("//ui:card_android"), "org.example.card", workspace)!!
    val overlay = runBlocking {
      preview.withHostPackage(workspace) { root ->
        val host = root.resolve("ui")
        val build = host.resolve("BUILD.bazel").readText()
        build.contains(original) shouldBe true
        build.contains("""name = "card_preview"""") shouldBe true
        build.contains("""deps = [":card_android"]""") shouldBe true
        build.contains("testonly = True") shouldBe true
        val manifest = host.resolve("card_preview_idea_manifest.xml").readText()
        manifest.contains("""android:debuggable="true"""") shouldBe true
        manifest.contains("androidx.compose.ui.tooling.PreviewActivity") shouldBe true
        Files.isSameFile(host.resolve("Card.kt"), pkg.resolve("Card.kt")) shouldBe true
        root
      }
    }
    overlay.exists() shouldBe false
    file.readText() shouldBe original
    pkg.resolve("Card.kt").readText() shouldBe "class Card"
    pkg.resolve("card_preview_idea_manifest.xml").exists() shouldBe false
  }

  @Test
  fun `a failed root package build still removes the overlay`(@TempDir workspace: Path) {
    val preview = PreviewTarget.from(Label.parse("//:card"), "org.example", workspace)!!
    workspace.resolve("BUILD").writeText("# root")
    lateinit var overlay: Path
    shouldThrow<IllegalStateException> {
      runBlocking {
        preview.withHostPackage(workspace) {
          overlay = it
          it.resolve("BUILD.bazel").readText().contains("# root") shouldBe true
          error("failure")
        }
      }
    }
    overlay.exists() shouldBe false
    workspace.resolve("BUILD").readText() shouldBe "# root"
  }

  @Test
  fun `labels and namespaces cannot inject rule or manifest content`() {
    val bin = Path.of("bin")
    PreviewTarget.from(Label.parse("//ui:malicious\"name"), "org.example", bin) shouldBe null
    PreviewTarget.from(Label.parse("//ui:card"), "org.example<", bin) shouldBe null
    PreviewTarget.from(Label.parse("//ui:../../outside"), "org.example", bin) shouldBe null
  }
}
