package org.jetbrains.bazel.workspace.importer

import com.intellij.platform.workspace.jps.entities.LibraryDependency
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.LibraryRoot
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.LibraryTypeId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.bazel.sync.workspace.languages.jvm.KotlinBuildTarget
import org.jetbrains.bsp.protocol.OutputLocation
import org.jetbrains.bsp.protocol.utils.StringUtils
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory

/** One typed library per KLIB. Kotlin infers a library's identity and built-ins from its root. */
@ApiStatus.Internal
object KlibLibraryBuilder {
  fun write(
    target: KotlinBuildTarget,
    resolve: (OutputLocation) -> Path?,
    urls: VirtualFileUrlManager,
    source: EntitySource,
    storage: MutableEntityStorage,
  ): List<LibraryDependency> {
    val kind = when (target.klibPlatform) {
      null -> return emptyList()
      "js" -> "kotlin.js"
      "wasm_js" -> "kotlin.wasm.js"
      "wasm_wasi" -> "kotlin.wasm.wasi"
      else -> "kotlin.native"
    }
    val libraries = target.klibLibraries.resolvePaths(resolve)
    val unpacked = target.klibManifests.resolvePaths(resolve).mapNotNullTo(mutableSetOf()) { it.parent?.parent }
    return (libraries + unpacked).distinct().map { path ->
      val url = if (path in unpacked || path.isDirectory()) {
        "file://${path.invariantSeparatorsPathString}"
      }
      else {
        "jar://${path.invariantSeparatorsPathString}!/"
      }
      val name = "Bazel $kind: ${path.fileName} [${StringUtils.md5Hash(url, 12)}]"
      val table = LibraryTableId.ProjectLibraryTableId
      if (storage.resolve(LibraryId(name, table)) == null) {
        val root = LibraryRoot(url.toResolvedVirtualFileUrl(urls), LibraryRootTypeId.COMPILED)
        storage.addEntity(
          LibraryEntity(name, table, listOf(root), source) {
            excludedRoots = arrayListOf()
            typeId = LibraryTypeId(kind)
          },
        )
      }
      toLibraryDependency(name, exported = false)
    }
  }
}
