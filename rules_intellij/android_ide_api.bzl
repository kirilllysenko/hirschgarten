"""Compile against the Android plugin installed alongside the target IDEA build."""

def _android_ide_api(ctx):
    home = ctx.getenv("ANDROID_IDE_PLUGIN_HOME")
    if not home:
        fail("Set --repo_env=ANDROID_IDE_PLUGIN_HOME=/path/to/plugins/android for the IDEA 263 Android plugin")
    jars = ["android.jar", "android-common.jar", "studio-platform.jar"]
    for jar in jars:
        src = ctx.path(home).get_child("lib").get_child(jar)
        if not src.exists:
            fail("Missing Android plugin API: %s" % src)
        ctx.symlink(src, jar)
    ctx.file("BUILD.bazel", """
load("@rules_java//java:java_import.bzl", "java_import")

java_import(
    name = "android_ide_api",
    jars = %s,
    neverlink = True,
    visibility = ["//visibility:public"],
)

java_import(
    name = "test_runtime",
    testonly = True,
    jars = %s,
    visibility = ["//visibility:public"],
)
""" % (jars, jars))

android_ide_api = repository_rule(implementation = _android_ide_api, local = True)
