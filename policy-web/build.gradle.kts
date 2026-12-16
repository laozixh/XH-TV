import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.planyourtv.web"
    compileSdk = 36

    defaultConfig {
        minSdk = 21
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":policy"))
    api(project(":policy-quiz"))
    implementation(project(":policy-runtime"))
    // The shared parent-center HTTP surface is served by the shell's embedded NanoHTTPD
    // server; the route table and response helpers live here.
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    // Policy reads its bundled curriculum through org.json; the Android stub jar
    // throws "not mocked" in JVM unit tests, so use the real implementation here.
    testImplementation("org.json:json:20231013")
}