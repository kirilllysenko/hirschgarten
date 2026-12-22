load("//:jvm.bzl", "jps_test", "jvm_library")

jvm_library(
    name = "bazel-android",
    srcs = glob(["src/**/*.kt"]),
    module_name = "intellij.bazel.android",
    resource_strip_prefix = "resources",
    resources = ["resources/intellij.bazel.android.xml"],
    visibility = ["//visibility:public"],
    deps = [
        "//intellij.bazel.backend:backend",
        "//intellij.bazel.commons:commons",
        "//intellij.bazel.core:core",
        "@android_ide_api",
    ],
)

# Isolate Android plugin classes from the regular IntelliJ platform test classpath.
jvm_library(
    name = "preview_services_test_lib",
    testonly = True,
    srcs = ["test/BazelFilePreviewServicesTest.kt"],
    associates = [":bazel-android"],
    module_name = "intellij.bazel.android.tests",
    deps = ["@android_ide_api//:test_runtime"],
)

jps_test(
    name = "preview_services_test",
    runtime_deps = [":preview_services_test_lib"],
)
