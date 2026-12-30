plugins {
    `kotlin-dsl`
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(libs.spotless)
    implementation(libs.lombok)
    implementation(libs.shadow)
    implementation("org.ow2.asm:asm:9.9.1")
    implementation("com.google.code.gson:gson:2.13.2")
}
