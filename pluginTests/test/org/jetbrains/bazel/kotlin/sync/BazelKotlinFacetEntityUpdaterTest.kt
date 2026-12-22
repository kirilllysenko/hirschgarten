package org.jetbrains.bazel.kotlin.sync

import com.intellij.facet.FacetManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.entities
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.testFramework.workspaceModel.updateProjectModel
import io.kotest.matchers.collections.shouldHaveSingleElement
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.runBlocking
import org.jetbrains.bazel.label.Label
import org.jetbrains.bazel.sync.BazelKotlinFacetEntityUpdater
import org.jetbrains.bazel.sync.workspace.languages.jvm.JvmBuildTarget
import org.jetbrains.bazel.sync.workspace.languages.jvm.KotlinBuildTarget
import org.jetbrains.bazel.sync.workspace.snapshot.WorkspaceTargetKey
import org.jetbrains.bazel.test.framework.BazelTestApplication
import org.jetbrains.bazel.test.framework.testproject.addJavaModule
import org.jetbrains.bazel.workspace.importer.KotlinOptions
import org.jetbrains.bsp.protocol.StringsCollection
import org.jetbrains.kotlin.cli.common.arguments.K2JSCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.K2NativeCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.KotlinWasmCompilerArguments
import org.jetbrains.kotlin.config.IKotlinFacetSettings
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.config.serializeComponentPlatforms
import org.jetbrains.kotlin.idea.facet.KotlinFacetType
import org.jetbrains.kotlin.idea.workspaceModel.KotlinSettingsEntity
import org.jetbrains.kotlin.idea.workspaceModel.modifyKotlinSettingsEntity
import org.jetbrains.kotlin.platform.js.JsPlatforms
import org.jetbrains.kotlin.platform.konan.NativePlatforms
import org.jetbrains.kotlin.platform.wasm.WasmPlatforms
import org.junit.jupiter.api.Test

@BazelTestApplication
class BazelKotlinFacetEntityUpdaterTest {
  private val project by projectFixture()

  @Test
  fun `should add KotlinFacet when given KotlinAddendum`() {
    runInEdtAndWait {
      // given
      val kotlinBuildTarget =
        KotlinBuildTarget(
          languageVersion = "1.8",
          apiVersion = "1.8",
          kotlincOptions = StringsCollection.of(listOf("-opt-in=com.example.ExperimentalApi")),
          associates = listOf("//target4", "//target5").map { WorkspaceTargetKey(label = Label.parse(it)) },
          moduleName = "kotlin-module",
        )
      val jvmBuildTarget = JvmBuildTarget()

      // when
      val retrievedFacetSettings = addToWorkspaceModelAndGetFacet(kotlinBuildTarget, jvmBuildTarget)

      // then
      retrievedFacetSettings.additionalVisibleModuleNames shouldBe kotlinBuildTarget.associates.map { it.label.toString() }
      retrievedFacetSettings
        .compilerArguments
        .shouldBeInstanceOf<K2JVMCompilerArguments>()
        .apply {
          moduleName shouldBe "kotlin-module"
          apiVersion shouldBe "1.8"
          languageVersion shouldBe "1.8"
          autoAdvanceLanguageVersion shouldBe false
          autoAdvanceApiVersion shouldBe false
          optIn.shouldNotBeNull() shouldHaveSingleElement "com.example.ExperimentalApi"
        }
    }
  }

  // https://youtrack.jetbrains.com/issue/BAZEL-2350
  @Test
  fun `should parse Kotlin version from kotlincOptions if rules_jvm is used and not rules_kotlin`() {
    runInEdtAndWait {
      // given
      val kotlinBuildTarget =
        KotlinBuildTarget(
          languageVersion = null,
          apiVersion = null,
          kotlincOptions = StringsCollection.of(listOf("-language-version=1.8", "-api-version=1.9")),
          associates = emptyList(),
          moduleName = "kotlin-module",
        )
      val jvmBuildTarget = JvmBuildTarget()

      // when
      val retrievedFacetSettings = addToWorkspaceModelAndGetFacet(kotlinBuildTarget, jvmBuildTarget)

      // then
      retrievedFacetSettings
        .compilerArguments
        .shouldBeInstanceOf<K2JVMCompilerArguments>()
        .apply {
          moduleName shouldBe "kotlin-module"
          apiVersion shouldBe "1.9"
          languageVersion shouldBe "1.8"
          autoAdvanceLanguageVersion shouldBe false
          autoAdvanceApiVersion shouldBe false
        }
    }
  }

  @Test
  fun `wasm facet survives workspace model serialization`() = runInEdtAndWait {
    val settings = klibSettings("wasm_js")
    settings.targetPlatform shouldBe WasmPlatforms.wasmJs
    settings.compilerArguments.shouldBeInstanceOf<KotlinWasmCompilerArguments>().wasmTarget shouldBe "wasm-js"
  }

  @Test
  fun `wasm wasi facet is distinct from wasm js`() = runInEdtAndWait {
    val settings = klibSettings("wasm_wasi")
    settings.targetPlatform shouldBe WasmPlatforms.wasmWasi
    settings.compilerArguments.shouldBeInstanceOf<KotlinWasmCompilerArguments>().wasmTarget shouldBe "wasm-wasi"
  }

  @Test
  fun `javascript facet keeps the module name`() = runInEdtAndWait {
    val settings = klibSettings("js")
    settings.targetPlatform?.serializeComponentPlatforms() shouldBe JsPlatforms.defaultJsPlatform.serializeComponentPlatforms()
    settings.compilerArguments.shouldBeInstanceOf<K2JSCompilerArguments>().moduleName shouldBe "klib"
  }

  @Test
  fun `native facet preserves the specific simulator architecture`() = runInEdtAndWait {
    val settings = klibSettings("ios_simulator_arm64")
    settings.targetPlatform shouldBe NativePlatforms.nativePlatformByTargetNames(listOf("ios_simulator_arm64"))
    settings.compilerArguments.shouldBeInstanceOf<K2NativeCompilerArguments>().target shouldBe "ios_simulator_arm64"
  }

  @Test
  fun `a resync updates the source set links on an existing Kotlin facet in both directions`(): Unit = timeoutRunBlocking {
    lateinit var live: IKotlinFacetSettings
    runInEdtAndWait {
      live = addToWorkspaceModelAndGetFacet(
        KotlinBuildTarget(null, null, StringsCollection.EMPTY, emptyList()),
        JvmBuildTarget(),
      )
    }
    val updater = BazelKotlinFacetEntityUpdater()
    for (targets in listOf(listOf("ui.commonMain"), emptyList())) {
      val kind = if (targets.isEmpty()) KotlinModuleKind.DEFAULT else KotlinModuleKind.SOURCE_SET_HOLDER
      runInEdtAndWait {
        WriteAction.compute<Unit, Throwable> {
          WorkspaceModel.getInstance(project).updateProjectModel { storage ->
            val entity = storage.entities<KotlinSettingsEntity>().single { it.module.name == "module1" }
            storage.modifyKotlinSettingsEntity(entity) {
              dependsOnModuleNames = targets.toMutableList()
              isHmppEnabled = targets.isNotEmpty()
              this.kind = kind
            }
          }
        }
      }
      updater.refreshSourceSets(project, setOf("module1"))
      live.dependsOnModuleNames shouldBe targets
      live.isHmppEnabled shouldBe targets.isNotEmpty()
      live.kind shouldBe kind
    }
  }

  private fun klibSettings(platform: String) = addToWorkspaceModelAndGetFacet(
    KotlinBuildTarget(
      languageVersion = null,
      apiVersion = null,
      kotlincOptions = StringsCollection.EMPTY,
      associates = emptyList(),
      moduleName = "klib",
      klibPlatform = platform,
    ),
    JvmBuildTarget(),
  )

  private fun addToWorkspaceModelAndGetFacet(
    kotlinBuildTarget: KotlinBuildTarget,
    jvmBuildTarget: JvmBuildTarget,
  ): IKotlinFacetSettings {
    @Suppress("UNUSED_VARIABLE")
    val unused = jvmBuildTarget // reserved for future SDK plumbing in this fixture
    val moduleName = "module1"

    WriteAction.compute<Unit, Throwable> {
      WorkspaceModel.getInstance(project).updateProjectModel {
        val returnedModuleEntity = it.addJavaModule(moduleName)
        addKotlinFacetEntity(kotlinBuildTarget, returnedModuleEntity, it)
      }
    }

    val moduleManager = ModuleManager.getInstance(project)
    val retrievedModule = moduleManager.findModuleByName(moduleName)
    retrievedModule.shouldNotBeNull()
    val facetManager = FacetManager.getInstance(retrievedModule)
    val facet = facetManager.getFacetByType(KotlinFacetType.TYPE_ID)
    facet.shouldNotBeNull()
    return facet.configuration.settings
  }

  private fun addKotlinFacetEntity(
    kotlinBuildTarget: KotlinBuildTarget,
    parentEntity: ModuleEntity,
    builder: MutableEntityStorage,
  ) = runBlocking {
    val kotlinOptions = KotlinOptions(
      languageVersion = kotlinBuildTarget.languageVersion,
      apiVersion = kotlinBuildTarget.apiVersion,
      moduleName = kotlinBuildTarget.moduleName,
      kotlincOptions = kotlinBuildTarget.kotlincOptions.asList(),
      klibPlatform = kotlinBuildTarget.klibPlatform,
    )
    BazelKotlinFacetEntityUpdater().addEntity(
      diff = builder,
      parentModuleEntity = parentEntity,
      kotlinOptions = kotlinOptions,
      isTestModule = false,
      associates = kotlinBuildTarget.associates.map { it.label.toString() }.toSet(),
    )
  }
}
