package org.jetbrains.bazel.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.bazel.commons.BazelStatus
import org.jetbrains.bazel.label.Label
import org.jetbrains.bazel.languages.projectview.syncFlags
import org.jetbrains.bazel.progress.TaskConsole
import org.jetbrains.bazel.server.BazelQueryOutput
import org.jetbrains.bazel.server.BazelQueryParams
import org.jetbrains.bazel.server.BazelServerFacade
import org.jetbrains.bazel.server.tasks.BuildTargetTask
import org.jetbrains.bsp.protocol.CompileParams
import org.jetbrains.bsp.protocol.TaskId
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteRecursively

// Retain the configuration used to resolve ui-tooling. Sync-only aspects and output groups
// must not replace the normal JAR and APK outputs of these builds.
internal fun BazelServerFacade.previewFlags(): List<String> = projectView.syncFlags.filter {
  it.startsWith("--config=") || it.startsWith("--define=") || it.startsWith("--//") || it.startsWith("--@")
}

internal class PreviewApkBuild(private val preview: PreviewTarget) : BuildTargetTask {
  override suspend fun build(
    server: BazelServerFacade,
    targetIds: List<Label>,
    buildConsole: TaskConsole,
    taskId: TaskId,
    debugFlags: List<String>,
  ): BazelStatus {
    val pkg = preview.owner.packagePath
    val hosts = server.query(
      BazelQueryParams("kind('android_binary rule', '//$pkg:all')", BazelQueryOutput.Labels, taskId, keepGoing = false),
    )
    if (hosts.status != BazelStatus.SUCCESS) {
      hosts.stderrLines.forEach { buildConsole.addMessage(taskId, it) }
      return hosts.status
    }

    suspend fun compile(flags: List<String>) =
      server.buildTargetCompile(CompileParams(taskId, targetIds, debugFlags + flags)).statusCode

    if (preview.label in hosts.result) return compile(emptyList())
    return withContext(Dispatchers.IO) {
      preview.withHostPackage(server.bazelInfo.workspaceRoot) { overlay ->
        compile(server.previewFlags() + "--package_path=$overlay:%workspace%")
      }
    }
  }
}

// Give just this invocation an extra rule in the library's own package. This keeps
// package-private visibility intact and never writes into the user's source tree.
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
internal suspend fun <T> PreviewTarget.withHostPackage(workspace: Path, build: suspend (Path) -> T): T {
  val root = Files.createTempDirectory("bazel-compose-")
  try {
    val pkg = owner.packagePath.toString()
    val src = workspace.resolve(pkg)
    val dest = Files.createDirectories(root.resolve(pkg))
    val buildFile = listOf("BUILD.bazel", "BUILD").map(src::resolve).first(Files::isRegularFile)
    val manifest = "${label.targetName}_idea_manifest.xml"
    Files.newDirectoryStream(src).use { entries ->
      for (entry in entries) {
        val name = entry.fileName.toString()
        if (name == "BUILD.bazel" || name == "BUILD") continue
        if (pkg.isEmpty() && name.startsWith("bazel-") && Files.isSymbolicLink(entry)) continue
        require(name != manifest) { "Preview manifest would shadow $entry" }
        Files.createSymbolicLink(dest.resolve(name), entry.toAbsolutePath())
      }
    }
    val host = """
      _idea_android_binary(
          name = "${label.targetName}",
          testonly = True,
          custom_package = "$applicationId",
          manifest = ":$manifest",
          manifest_values = {
              "applicationId": "$applicationId",
              "minSdkVersion": "26",
              "targetSdkVersion": "36",
              "versionCode": "1",
              "versionName": "1.0",
          },
          tags = ["manual"],
          visibility = ["//visibility:private"],
          deps = [":${owner.targetName}"],
      )
    """.trimIndent()
    val load = """load("@rules_android//android:rules.bzl", _idea_android_binary = "android_binary")"""
    Files.writeString(dest.resolve("BUILD.bazel"), "$load\n${Files.readString(buildFile)}\n\n$host\n")
    Files.writeString(
      dest.resolve(manifest),
      """
        <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$applicationId">
          <application android:debuggable="true" android:label="Compose Preview" android:theme="@android:style/Theme.Material.Light.NoActionBar">
            <activity android:name="androidx.compose.ui.tooling.PreviewActivity" android:exported="true"/>
          </application>
        </manifest>
      """.trimIndent(),
    )
    return build(root)
  }
  finally {
    root.deleteRecursively()
  }
}
