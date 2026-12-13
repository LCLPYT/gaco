plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

extra["kibuModules"] = listOf(
    "kibu-assets-api",
)

extra["gacoModules"] = listOf<String>()

dependencies {
    implementation(libs.sqlite.jdbc)
    implementation(libs.kotaml.core)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.commons.text)
    testImplementation(libs.kotlinx.coroutines.test)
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
