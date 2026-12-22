load("//:jvm.bzl", "jvm_library")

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
