# Android and Kotlin KLIB import

This branch targets IntelliJ IDEA 2026.3 (build 263). Bazel owns compilation. The plugin imports the resulting project model into IntelliJ IDEA.

## Build and install

```sh
bazel build //:plugin-bazel_zip
bazel test //pluginTests:android_klib_test --test_output=errors
```

The ZIP is at `out/bazel-bin/plugin-bazel.zip`. It uses the same plugin ID as the Marketplace Bazel plugin, so installing it replaces that plugin in the selected IDE profile. Use a separate profile to try the fork alongside a normal installation.

1. Enable the Kotlin and Android plugins. For Compose Preview, also enable the Compose and design tools plugins.
2. Register the Android SDK platform used by the Bazel toolchain in **Project Structure → SDKs**.
3. Open **Settings → Plugins → ⚙ → Install Plugin from Disk**, select the ZIP, and restart the IDE.
4. Run a full Bazel sync to deploy the new aspect. Build the Android library containing the composable. For files shared between platforms, select the Android target as the analysis context.

## Android

The aspect recognizes Android library, binary and test rules, including `kt_android_library`. It exports the namespace, manifest, resource files, assets and SDK platform. If a library supplies a namespace without a manifest, the aspect writes a minimal manifest under Bazel's output tree for the IDE.

With the Android facet type registered, the importer assigns the matching Android SDK and exposes the full Bazel JAR as the module compiler output. The non-Gradle Android class finder reads this JAR. Rebuild the target after source changes. A missing matching SDK leaves the module on its Java SDK. Without the Android plugin, ordinary JVM import still works.

Sync requests the `intellij-android` output group to materialize manifests, AAR classes and the generated resource JARs for each `aar_import`. These contain classes such as `androidx.customview.poolingcontainer.R$id` that the Compose renderer loads. The library's own compiled code still requires a Bazel build.

For Compose Preview, include `ui-tooling-preview` in the source set containing the preview and `ui-tooling` on the Android classpath. Open a Kotlin file containing a composable annotated with `@Preview` and select **Split**. If a shared file resolves to a different platform, sync the Android library target alone to isolate the source set. The Android Design Tools plugin provides the renderer. Device deployment and Gradle variants are outside this integration.

## Kotlin KLIBs

A source rule qualifies when it declares a string `platform`, has `srcs` or `shared_srcs`, and exposes a `.klib` in `DefaultInfo.files`. Use `js`, `wasm_js`, `wasm_wasi` or a Kotlin/Native target name such as `ios_arm64` or `ios_simulator_arm64`. The workspace must enable the Kotlin aspect through `rules_kotlin`. A JVM provider on the source rule is optional.

* Local compilations use module dependencies. Packed libraries are collected from `deps`, `exports`, `libraries` and `friend`, including transitive filegroup contents.
* For Kotlin/Native, an optional `_compiler` distribution supplies the unpacked standard library and target-specific platform libraries under `klib/common` and `klib/platform/<target>`.
* Each compilation gets its own Kotlin platform and compiler arguments. The importer reuses typed project libraries across modules and leaves the JVM SDK off KLIB modules.

The focused tests cover bundled aspect deployment, workspace entities, SDK and JAR selection, typed library reuse and Kotlin facet serialization. The Android module test injects an SDK registry into the importer. It does not run the Android renderer.

## Maintaining the aspect

`MODULE.bazel` applies `aspect-sdk/android_klib.patch` to the pinned IntelliJ aspect SDK. The patch keeps the Starlark producers and the protobuf schema in the same build. It also preserves the classpath locations of the bundled aspect archive and configuration when Bazel builds the SDK as an external repository.
