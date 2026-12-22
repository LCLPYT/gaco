plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

extra["kibuModules"] = listOf(
    "kibu-assets-api",
)

extra["gacoModules"] = listOf<String>()

kotlin {
    explicitApi()
}

sourceSets {
    create("example") {
        compileClasspath += sourceSets.main.get().compileClasspath + sourceSets.main.get().output
        runtimeClasspath += sourceSets.main.get().runtimeClasspath + sourceSets.main.get().output
    }
}

dependencies {
    implementation(libs.kotaml.core)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.commons.text)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.fabric.language.kotlin)
}

publishing {
    publications {
        named<MavenPublication>("mavenJava") {
            pom {
                name = "gaco-asset-repo"
                description = "Provides an API for interacting with asset repositories"
            }
        }
    }
}

tasks.register<JavaExec>("runKotlinExample") {
    classpath = sourceSets["example"].runtimeClasspath
    mainClass = "KotlinExampleKt"
}

tasks.register<JavaExec>("runJavaExample") {
    classpath = sourceSets["example"].runtimeClasspath
    mainClass = "JavaExample"
}
