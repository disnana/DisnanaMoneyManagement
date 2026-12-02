plugins {
    id("com.android.application") version "9.3.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
}

val prebuiltRustJni = providers.gradleProperty("maneRustJniDir")
val kotlinOnly = providers.gradleProperty("maneKotlinOnly").map(String::toBoolean).orElse(false)
val rustAbis = providers.gradleProperty("maneRustAbis").orElse("arm64-v8a,armeabi-v7a,x86,x86_64")
val generatedRustJni = layout.buildDirectory.dir("generated/rustJni")
val nativeBuildScript = rootProject.file("build-rust-android.sh")

val buildRustJni = tasks.register<Exec>("buildRustJni") {
    inputs.file(nativeBuildScript)
    inputs.files(rootProject.fileTree("rust") {
        include("Cargo.toml", "Cargo.lock", "src/**")
    })
    inputs.property("abis", rustAbis)
    outputs.dir(generatedRustJni)
    commandLine("bash", nativeBuildScript.absolutePath, generatedRustJni.get().asFile.absolutePath, rustAbis.get())
}

android {
    namespace = "com.disnana.manechan.nativeapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.disnana.mane_chan.native"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildFeatures {
        compose = true
    }
    buildTypes {
        create("receiptQa") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".receiptqa"
            versionNameSuffix = "-receipt-qa"
            matchingFallbacks += "debug"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    if (prebuiltRustJni.isPresent) {
        sourceSets.getByName("main").jniLibs.srcDir(file(prebuiltRustJni.get()))
    } else if (!kotlinOnly.get()) {
        sourceSets.getByName("main").jniLibs.srcDir(generatedRustJni.get().asFile)
    }
}

if (!prebuiltRustJni.isPresent && !kotlinOnly.get()) {
    tasks.named("preBuild").configure { dependsOn(buildRustJni) }
}

dependencies {
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment:1.8.9")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
}
