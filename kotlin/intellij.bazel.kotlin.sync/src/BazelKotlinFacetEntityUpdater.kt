package org.jetbrains.bazel.sync

import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.storage.MutableEntityStorage
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.bazel.workspace.importer.KotlinFacetEntityUpdater
import org.jetbrains.bazel.workspace.importer.KotlinOptions
import org.jetbrains.kotlin.cli.common.arguments.CommonCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.K2JSCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.K2NativeCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.KotlinWasmCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.parseCommandLineArguments
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.config.KotlinFacetSettings
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.config.serializeComponentPlatforms
import org.jetbrains.kotlin.idea.facet.KotlinFacetType
import org.jetbrains.kotlin.idea.workspaceModel.CompilerArgumentsSerializer
import org.jetbrains.kotlin.idea.workspaceModel.CompilerSettingsData
import org.jetbrains.kotlin.idea.workspaceModel.KotlinSettingsEntity
import org.jetbrains.kotlin.idea.workspaceModel.KotlinSettingsEntityBuilder
import org.jetbrains.kotlin.idea.workspaceModel.kotlinSettings
import org.jetbrains.kotlin.platform.js.JsPlatforms
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.platform.konan.NativePlatforms
import org.jetbrains.kotlin.platform.wasm.WasmPlatforms

@ApiStatus.Internal
class BazelKotlinFacetEntityUpdater : KotlinFacetEntityUpdater {
  override fun addEntity(
    diff: MutableEntityStorage,
    parentModuleEntity: ModuleEntity,
    kotlinOptions: KotlinOptions?,
    isTestModule: Boolean,
    associates: Set<String>,
  ) {
    val commonModule = kotlinOptions?.commonModuleName
    val compilerArguments = kotlinOptions?.compilerArguments(parentModuleEntity.name)
    val kotlinSettingsEntity =
      calculateKotlinSettingsEntity(compilerArguments, parentModuleEntity, isTestModule, associates, commonModule)
    diff.addKotlinSettingsEntity(parentModuleEntity, kotlinSettingsEntity)
  }

  private fun KotlinOptions.compilerArguments(ideaModuleName: String): CommonCompilerArguments {
    val arguments = when (val platform = klibPlatform) {
      null -> parseCommandLineArguments(K2JVMCompilerArguments::class, kotlincOptions).apply {
        moduleName = if (ideaModuleName == commonModuleName) ideaModuleName else this@compilerArguments.moduleName
      }
      "js" -> K2JSCompilerArguments().apply { moduleName = this@compilerArguments.moduleName }
      "wasm_js", "wasm_wasi" -> KotlinWasmCompilerArguments().apply {
        moduleName = this@compilerArguments.moduleName
        wasmTarget = platform.replace('_', '-')
      }
      else -> K2NativeCompilerArguments().apply {
        moduleName = this@compilerArguments.moduleName
        target = platform
        produce = "library"
      }
    }
    languageVersion?.let { arguments.languageVersion = it }
    apiVersion?.let { arguments.apiVersion = it }
    arguments.autoAdvanceLanguageVersion = false
    arguments.autoAdvanceApiVersion = false
    if (commonModuleName != null) arguments.multiPlatform = true
    return arguments
  }

  private fun calculateKotlinSettingsEntity(
    compilerArguments: CommonCompilerArguments?,
    parentModuleEntity: ModuleEntity,
    isTestModule: Boolean,
    associates: Set<String>,
    commonModule: String?,
  ) = KotlinSettingsEntity(
    moduleId = parentModuleEntity.symbolicId,
    name = KotlinFacetType.NAME,
    sourceRoots = emptyList(),
    configFileItems = emptyList(),
    useProjectSettings = false,
    implementedModuleNames = emptyList(),
    dependsOnModuleNames = listOfNotNull(commonModule?.takeUnless { it == parentModuleEntity.name }),
    additionalVisibleModuleNames = associates.toMutableSet(),
    sourceSetNames = if (commonModule == parentModuleEntity.name) listOf("commonMain") else emptyList(),
    isTestModule = isTestModule,
    externalProjectId = "",
    isHmppEnabled = commonModule != null,
    pureKotlinSourceFolders = emptyList(),
    kind = if (commonModule != null) KotlinModuleKind.SOURCE_SET_HOLDER else KotlinModuleKind.DEFAULT,
    externalSystemRunTasks = emptyList(),
    version = KotlinFacetSettings.CURRENT_VERSION,
    flushNeeded = true,
    entitySource = parentModuleEntity.entitySource,
  ) {
    this.productionOutputPath = ""
    this.testOutputPath = ""
    this.compilerArguments = compilerArguments?.let {
      CompilerArgumentsSerializer.serializeToString(it)
    } ?: ""
    this.compilerSettings =
      CompilerSettingsData(
        additionalArguments = "",  // We already set arguments via this.compilerArguments. Don't duplicate to avoid red code
        scriptTemplates = "",
        scriptTemplatesClasspath = "",
        copyJsLibraryFiles = false,
        outputDirectoryForJsLibraryFiles = "",
      )
    this.targetPlatform = when (compilerArguments) {
      is K2JVMCompilerArguments -> compilerArguments.jvmTarget?.let { JvmTarget.fromString(it) }?.let {
        JvmPlatforms.jvmPlatformByTargetVersion(it)
      }
      is K2NativeCompilerArguments -> NativePlatforms.nativePlatformByTargetNames(listOfNotNull(compilerArguments.target))
      is KotlinWasmCompilerArguments -> if (compilerArguments.wasmTarget == "wasm-wasi") WasmPlatforms.wasmWasi else WasmPlatforms.wasmJs
      is K2JSCompilerArguments -> JsPlatforms.defaultJsPlatform
      else -> null
    }?.serializeComponentPlatforms() ?: ""
  }

  private fun MutableEntityStorage.addKotlinSettingsEntity(
    parentModuleEntity: ModuleEntity,
    kotlinSettingsEntity: KotlinSettingsEntityBuilder,
  ): KotlinSettingsEntity {
    val updatedParentModuleEntity =
      modifyModuleEntity(parentModuleEntity) {
        this.moduleSettings += kotlinSettingsEntity
      }

    return updatedParentModuleEntity.kotlinSettings.last()
  }
}
