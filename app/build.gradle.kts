plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.evin.wifiexplorer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.evin.wifiexplorer"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }

    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.15" }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    constraints {
        implementation("org.bouncycastle:bcprov-jdk18on:1.84") {
            version { strictly("1.84") }
            because("Prevent incompatible Bouncy Castle versions from producing duplicate classes")
        }
        implementation("org.bouncycastle:bcutil-jdk18on:1.84") {
            version { strictly("1.84") }
        }
    }
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    // LAN file access: SMB2/3, SFTP and FTP.
    implementation("com.hierynomus:smbj:0.15.0")
    implementation("com.hierynomus:sshj:0.41.2")
    implementation("commons-net:commons-net:3.13.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
