# Android and Kotlin KLIB import

This branch targets IntelliJ IDEA 2026.3 (build 263). Bazel owns compilation. The plugin imports the resulting project model into IntelliJ IDEA.

## Build and install

The standalone build uses the Android plugin matching the target IDE as a compile-only SDK. Point `ANDROID_IDE_PLUGIN_HOME` at the directory containing its `lib` folder. The Android plugin JARs stay out of the distribution.

```sh
export ANDROID_IDE_PLUGIN_HOME="/path/to/plugins/android"
bazel build --repo_env=ANDROID_IDE_PLUGIN_HOME //:plugin-bazel_zip
bazel test --repo_env=ANDROID_IDE_PLUGIN_HOME --test_output=errors \
  //pluginTests:android_klib_test //intellij.bazel.android:preview_services_test
```

The ZIP is at `out/bazel-bin/plugin-bazel.zip`. It uses the same plugin ID as the Marketplace Bazel plugin, so installing it replaces that plugin in the selected IDE profile. Use a separate profile to try the fork alongside a normal installation.

1. Enable the Kotlin and Android plugins. For Compose Preview, also enable the Compose and design tools plugins.
2. Register the Android SDK platform used by the Bazel toolchain in **Project Structure → SDKs**.
3. Open **Settings → Plugins → ⚙ → Install Plugin from Disk**, select the ZIP, and restart the IDE.
4. Run a full Bazel sync to deploy the aspect and import shared Kotlin source sets.

## Android

The aspect recognizes Android library, binary and test rules, including `kt_android_library`. It exports the namespace, manifest, resource files, assets and SDK platform. If a library supplies a namespace without a manifest, the aspect writes a minimal manifest under Bazel's output tree for the IDE.

With the Android facet type registered, the importer assigns the matching Android SDK and exposes the full Bazel JAR as the module compiler output. The non-Gradle Android class finder reads this JAR. A missing matching SDK leaves the module on its Java SDK. Without the Android plugin, ordinary JVM import still works.

Sync requests the `intellij-android` output group to materialize manifests, AAR classes and the generated resource JARs for each `aar_import`. These contain classes such as `androidx.customview.poolingcontainer.R$id` that the Compose renderer loads. A Bazel build supplies the library's own compiled code.

For Compose Preview, include `ui-tooling-preview` in the source set containing the preview and `ui-tooling` on the Android classpath. Open a Kotlin file containing a composable annotated with `@Preview` and select **Split**. The Android Design Tools plugin provides the renderer.

### Shared Kotlin previews

Import the Android library and its other platform targets together. When the Android compiler options declare the shared files with `-Xcommon-sources=`, the importer gives them a single `commonMain` module and links the platform modules to it through Kotlin's `dependsOn` relationship. This lets IDEA discover previews in shared files regardless of platform import order. The shared module uses the Android library's JVM classpath for IDE analysis. Bazel still compiles each target with its own options.

The importer matches production files in the same Bazel package. It preserves existing ownership for partial overlaps, merged directory roots and ambiguous Android libraries. If an app also imports another configuration of the same library, preview rendering prefers the output under the current `bazel-bin` so a direct library rebuild refreshes the preview.

The editor looks up preview services twice. `BazelFilePreviewServices` handles the Bazel project system and delegates target creation to Android. Android's default service handles the resulting facet-backed target. Each lookup requires exactly one match.

### Recompilation in the editor

When a Kotlin preview becomes visible in a trusted Bazel project, the plugin builds its Android library. After an edit, it waits one second for typing to stop, saves the visible preview document and builds again. Edits during a build queue one follow-up build. A successful build tells the Android renderer to reload compiled classes. Build failures appear in the Bazel console. A hidden preview does not trigger builds.

### Run and Debug Preview on Android

Select a device in IDEA, then use **Run Preview** or **Debug Preview**. Set a Kotlin line breakpoint in the composable before debugging. The runner replaces the Gradle task with a Bazel build. Android's runner installs the signed APK, starts Compose's `PreviewActivity` and attaches the debugger for Debug.

For a main-workspace Android library, the plugin generates a test-only `android_binary` when no sibling preview binary exists. It adds a temporary package to this build's `--package_path`, reusing the original package's BUILD file and sources. The temporary package keeps private library dependencies accessible and is removed after the build. The checkout stays unchanged.

* The workspace must supply `@rules_android//android:rules.bzl` and an Android SDK. Include Compose `ui-tooling` in the library's Android runtime dependencies for the preview configuration. The generated host uses min SDK 26 and target SDK 36. The plugin includes the project view's sync configuration and feature flags so IDE-only tooling dependencies can stay out of production builds.
* The conventional host for `//ui:buttons_android` or `//ui:buttons` with namespace `example.buttons` is `//ui:buttons_preview` with application ID `example.buttons.preview`. Use a distinct namespace for each installed host.
* To customize the host, declare that binary yourself. Have it produce `buttons_preview.apk`, depend on the library and Compose `ui-tooling`, and export `androidx.compose.ui.tooling.PreviewActivity` in its manifest. Use a debuggable build for Debug Preview. Keep this host test-only. It may be tagged `manual`.

Editing a preview updates the editor rendering. Use Run or Debug again to update an installed preview. Live Edit and production application deployment are outside this integration.

## Kotlin KLIBs

A source rule qualifies when it declares a string `platform`, has `srcs` or `shared_srcs`, and exposes a `.klib` in `DefaultInfo.files`. Use `js`, `wasm_js`, `wasm_wasi` or a Kotlin/Native target name such as `ios_arm64` or `ios_simulator_arm64`. The workspace must enable the Kotlin aspect through `rules_kotlin`. A JVM provider on the source rule is optional.

* Local compilations use module dependencies. Packed libraries are collected from `deps`, `exports`, `libraries` and `friend`, including transitive filegroup contents.
* For Kotlin/Native, an optional `_compiler` distribution supplies the unpacked standard library and target-specific platform libraries under `klib/common` and `klib/platform/<target>`.
* Each compilation gets its own Kotlin platform and compiler arguments. The importer reuses typed project libraries across modules and leaves the JVM SDK off KLIB modules.

The focused tests cover bundled aspect deployment, shared source ownership, SDK and JAR selection, typed library reuse, Kotlin facet serialization, preview target resolution and before-run task replacement. The preview services test checks the module descriptor and both editor lookups against the Android plugin. To verify rendering, open a shared preview in **Split**, change its text and check that the new text appears after the library build. Repeat with an Android-only preview.

## Maintaining the aspect

`MODULE.bazel` applies `aspect-sdk/android_klib.patch` to the pinned IntelliJ aspect SDK. The patch keeps the Starlark producers and the protobuf schema in the same build. It also preserves the classpath locations of the bundled aspect archive and configuration when Bazel builds the SDK as an external repository.
