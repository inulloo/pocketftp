plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "net.inull.pocketftp"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "net.inull.pocketftp"
        minSdk = 31
        targetSdk = 37
        versionCode = 5
        versionName = "0.6.2.8"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/INDEX.LIST",
                "META-INF/*.SF",
                "META-INF/*.DSA",
                "META-INF/*.RSA",
            )
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val version = output.versionName.get()   // 来自 defaultConfig.versionName
            output.outputFileName.set("PocketFTP-$version-${variant.name}.apk")
        }
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.ftpserver.core)
    implementation(libs.mina.core)
    implementation(libs.slf4j.simple)
    implementation(libs.commons.net)
    implementation(libs.jsch)
    implementation(libs.bcprov)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}






