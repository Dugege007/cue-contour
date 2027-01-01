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

sourceSets.test {
    resources.srcDir(rootProject.layout.projectDirectory.dir("test-data"))
}

dependencies {
    testImplementation(libs.kotlin.test.junit)
}

// 仅电脑离线复算使用。主代码不引入文件系统、解码器、Android 或测试库。
tasks.register<Jar>("replayJar") {
    dependsOn(tasks.testClasses)
    archiveFileName.set("cue-replay.jar")
    manifest.attributes["Main-Class"] = "io.github.dugege007.cuecontour.core.ReplayCapture"
    from(sourceSets.main.get().output)
    from(sourceSets.test.get().output.classesDirs) {
        include("**/ReplayCapture.class", "**/ReplayCapture\$*.class", "**/ReplayPatches.class", "**/ReplayPatches\$*.class")
    }
    val runtime = configurations.runtimeClasspath
    from({ runtime.get().filter { it.name.startsWith("kotlin-stdlib-") }.map { zipTree(it) } }) {
        include("kotlin/**")
    }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
