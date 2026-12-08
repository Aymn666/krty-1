// Top-level build file where you can add configuration options common to all sub-projects/modules.
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction

plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.google.devtools.ksp) apply false
  alias(libs.plugins.secrets) apply false
  alias(libs.plugins.google.services) apply false
}

abstract class BumpVersionTask : DefaultTask() {
  @get:Internal
  abstract val versionFile: RegularFileProperty

  @get:Input
  abstract val incrementPatchName: Property<Boolean>

  @TaskAction
  fun bump() {
    val propsFile = versionFile.get().asFile
    val props = Properties().apply {
      if (propsFile.exists()) {
        propsFile.inputStream().use { load(it) }
      }
    }
    val currentCode = props.getProperty("VERSION_CODE")?.trim()?.toIntOrNull() ?: 1
    val currentName = props.getProperty("VERSION_NAME")?.trim()?.takeIf { it.isNotEmpty() } ?: "1.0.0"
    val nextCode = currentCode + 1

    val nextName = if (incrementPatchName.get()) {
      val parts = currentName.split('.').toMutableList()
      while (parts.size < 3) {
        parts.add("0")
      }
      val patch = parts[2].toIntOrNull() ?: 0
      parts[2] = (patch + 1).toString()
      parts.take(3).joinToString(".")
    } else {
      currentName
    }

    propsFile.writeText("VERSION_CODE=$nextCode\nVERSION_NAME=$nextName\n")
    println("Updated version.properties -> VERSION_CODE=$nextCode, VERSION_NAME=$nextName")
  }
}

val rootVersionFile = layout.projectDirectory.file("version.properties")

tasks.register<BumpVersionTask>("bumpVersionCode") {
  group = "versioning"
  description = "Increments VERSION_CODE by 1 in version.properties"
  versionFile.set(rootVersionFile)
  incrementPatchName.set(false)
  outputs.upToDateWhen { false }
}

tasks.register<BumpVersionTask>("bumpPatchVersion") {
  group = "versioning"
  description = "Increments VERSION_CODE by 1 and patch segment of VERSION_NAME in version.properties"
  versionFile.set(rootVersionFile)
  incrementPatchName.set(true)
  outputs.upToDateWhen { false }
}
