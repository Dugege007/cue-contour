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
