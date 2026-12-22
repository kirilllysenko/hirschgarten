package org.jetbrains.bazel.workspace.importer

import com.intellij.facet.FacetTypeRegistry
import com.intellij.openapi.application.readAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.workspace.jps.entities.FacetEntity
import com.intellij.platform.workspace.jps.entities.FacetEntityTypeId
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.storage.MutableEntityStorage
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.bazel.sync.workspace.languages.jvm.AndroidBuildTarget
import org.jetbrains.bsp.protocol.OutputLocation
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/** Import the non-Gradle Android facet without requiring the Android plugin in every IDE. */
@ApiStatus.Internal
class AndroidFacetBuilder(private val sdks: Map<String, SdkId>) {
  fun sdkFor(platform: String?): SdkId? =
    if (platform != null) sdks[platform] else sdks.values.firstOrNull()

  companion object {
    private const val TYPE = "android"
    private const val SDK_TYPE = "Android SDK"

    suspend fun create(): AndroidFacetBuilder? = readAction {
      if (FacetTypeRegistry.getInstance().findFacetType(TYPE) == null) return@readAction null
      val sdks = mutableMapOf<String, SdkId>()
      for (sdk in ProjectJdkTable.getInstance().allJdks) {
        if (sdk.sdkType.name != SDK_TYPE) continue
        val jar = sdk.rootProvider.getUrls(OrderRootType.CLASSES).firstOrNull { it.endsWith("/android.jar!/") } ?: continue
        val platform = jar.substringBeforeLast("/android.jar!/").substringAfterLast('/')
        sdks.putIfAbsent(platform, SdkId(sdk.name, SDK_TYPE))
      }
      AndroidFacetBuilder(sdks.toSortedMap { a, b -> StringUtil.naturalCompare(b, a) })
    }
  }

  fun write(
    target: AndroidBuildTarget,
    base: Path,
    resolve: (OutputLocation) -> Path?,
    module: ModuleEntity,
    storage: MutableEntityStorage,
  ) {
    val resources = target.resources.resolvePaths(resolve).mapNotNull { it.parent?.parent }.distinct()
    val assets = target.assetsDir?.let { base.resolve(it) } ?: target.assets.resolvePaths(resolve)
      .firstNotNullOfOrNull { file -> generateSequence(file.parent) { it.parent }.firstOrNull { it.fileName?.toString() == "assets" } }
    val manifest = target.manifests.resolvePaths(resolve).firstOrNull()
    val facet = FacetEntity("Android", FacetEntityTypeId(TYPE), module.entitySource) {
      configurationXmlTag = configuration(base, target.namespace, target.isLibrary, manifest, resources, assets)
    }
    storage.modifyModuleEntity(module) { moduleSettings += facet }
  }

  // AndroidProjectRootUtil resolves these paths relative to the external system's linkedProjectPath.
  private fun configuration(
    base: Path,
    namespace: String?,
    isLibrary: Boolean,
    manifest: Path?,
    resources: List<Path>,
    assets: Path?,
  ): String {
    val xml = Element("configuration")
    fun option(name: String, value: String) {
      xml.addContent(Element("option").setAttribute("name", name).setAttribute("value", value))
    }
    fun relative(path: Path): String? =
      if (path.root == base.root) "/" + base.relativize(path).invariantSeparatorsPathString else null

    option("PROJECT_TYPE", if (isLibrary) "1" else "0")
    option("ALLOW_USER_CONFIGURATION", "false")
    if (namespace != null) {
      option("USE_CUSTOM_MANIFEST_PACKAGE", "true")
      option("CUSTOM_MANIFEST_PACKAGE", namespace)
    }
    manifest?.let(::relative)?.let { option("MANIFEST_FILE_RELATIVE_PATH", it) }
    assets?.let(::relative)?.let { option("ASSETS_FOLDER_RELATIVE_PATH", it) }
    val roots = resources.mapNotNull(::relative).distinct()
    roots.firstOrNull()?.let { option("RES_FOLDER_RELATIVE_PATH", it) }
    if (roots.size > 1) {
      val list = Element("list")
      roots.drop(1).forEach { list.addContent(Element("option").setAttribute("value", it)) }
      xml.addContent(Element("option").setAttribute("name", "RES_OVERLAY_FOLDERS").addContent(list))
    }
    return JDOMUtil.writeElement(xml)
  }
}
