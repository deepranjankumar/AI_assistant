import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Real-model tests run only when the desktop native libraries and model files are present:
//   ./gradlew :engine:test -PnativeDir=<dir with libdeepranjan_*.so> -PmodelsDir=<dir with models>
tasks.test {
    val nativeDir = (findProperty("nativeDir") as String?) ?: System.getenv("DEEPRANJAN_NATIVE_DIR")
    val modelsDir = (findProperty("modelsDir") as String?) ?: System.getenv("DEEPRANJAN_MODELS_DIR")
    nativeDir?.let { systemProperty("deepranjan.native.dir", it) }
    modelsDir?.let { systemProperty("deepranjan.models.dir", it) }
    inputs.property("nativeDir", nativeDir ?: "")
    inputs.property("modelsDir", modelsDir ?: "")
    maxHeapSize = "2g"
    testLogging { events("failed", "skipped"); showStandardStreams = true }
}
