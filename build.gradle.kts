// Top-level build file where you can add configuration options common to all sub-projects/modules.
import java.io.File
import java.util.Properties

plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.google.devtools.ksp) apply false
  alias(libs.plugins.secrets) apply false
  alias(libs.plugins.google.services) apply false
}

val versionPropsPath = layout.projectDirectory.file("version.properties").asFile.absolutePath

tasks.register("bumpVersionCode") {
  group = "versioning"
  description = "Increments VERSION_CODE by 1 in version.properties"
  outputs.upToDateWhen { false }
  doLast {
    val propsFile = File(versionPropsPath)
    val props = Properties().apply {
      if (propsFile.exists()) {
        propsFile.inputStream().use { load(it) }
      }
    }
    val currentCode = props.getProperty("VERSION_CODE")?.trim()?.toIntOrNull() ?: 1
    val currentName = props.getProperty("VERSION_NAME")?.trim()?.takeIf { it.isNotEmpty() } ?: "1.0.0"
    val nextCode = currentCode + 1
    propsFile.writeText("VERSION_CODE=$nextCode\nVERSION_NAME=$currentName\n")
    println("Updated version.properties -> VERSION_CODE=$nextCode, VERSION_NAME=$currentName")
  }
}

tasks.register("bumpPatchVersion") {
  group = "versioning"
  description = "Increments VERSION_CODE by 1 and patch segment of VERSION_NAME in version.properties"
  outputs.upToDateWhen { false }
  doLast {
    val propsFile = File(versionPropsPath)
    val props = Properties().apply {
      if (propsFile.exists()) {
        propsFile.inputStream().use { load(it) }
      }
    }
    val currentCode = props.getProperty("VERSION_CODE")?.trim()?.toIntOrNull() ?: 1
    val currentName = props.getProperty("VERSION_NAME")?.trim()?.takeIf { it.isNotEmpty() } ?: "1.0.0"
    val nextCode = currentCode + 1

    val parts = currentName.split('.').toMutableList()
    while (parts.size < 3) {
      parts.add("0")
    }
    val patch = parts[2].toIntOrNull() ?: 0
    parts[2] = (patch + 1).toString()
    val nextName = parts.take(3).joinToString(".")

    propsFile.writeText("VERSION_CODE=$nextCode\nVERSION_NAME=$nextName\n")
    println("Updated version.properties -> VERSION_CODE=$nextCode, VERSION_NAME=$nextName")
  }
}

