plugins {
    alias(gravitySdk.plugins.android.library)
    alias(gravitySdk.plugins.jetbrains.kotlin.android)
    alias(gravitySdk.plugins.jetbrains.kotlin.serialization)
    alias(gravitySdk.plugins.compose.compiler)
    id("maven-publish")
}

android {
    namespace = "ai.gravityfield.gravity_sdk"
    compileSdk = 35

    defaultConfig {
        minSdk = 21

        testInstrumentationRunner = "ai.gravityfield.gravity_sdk.LocalFixtureTestRunner"
        consumerProguardFiles("consumer-rules.pro")

        resValue("string", "gravity_sdk_version", project.property("SDK_VERSION").toString())
    }

    testOptions {
        targetSdk = 35
        unitTests.isIncludeAndroidResources = true
    }

    sourceSets {
        getByName("test").java.srcDir("src/testSupport/java")
        getByName("androidTest").java.srcDir("src/testSupport/java")
        getByName("androidTest").assets.srcDir("src/test/resources/feature-parity")
    }

    buildFeatures {
        compose = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.1"
    }
}

afterEvaluate {
    publishing {
        repositories {
            maven {
                name = "local"
                url = uri("repository")
            }
        }

        publications {
            create<MavenPublication>("release")
            {
                groupId = "ai.gravityfield"
                artifactId = "gravity-sdk"
                version = project.property("SDK_VERSION").toString()
                from(components["release"])
                pom {
                    name.set("GravitySDK")
                }
            }
        }
    }
}

dependencies {

    implementation(gravitySdk.androidx.activity.compose)
    implementation(gravitySdk.androidx.core.ktx)
    implementation(gravitySdk.androidx.appcompat)
    implementation(gravitySdk.material)
    implementation(platform(gravitySdk.androidx.compose.bom))
    implementation(gravitySdk.androidx.ui)
    implementation(gravitySdk.androidx.ui.graphics)
    implementation(gravitySdk.androidx.ui.tooling.preview)
    implementation(gravitySdk.androidx.material3)
    implementation(gravitySdk.ktor.client.core)
    implementation(gravitySdk.ktor.client.okhttp)
    implementation(gravitySdk.ktor.client.logging)
    implementation(gravitySdk.ktor.client.content.negotiation)
    implementation(gravitySdk.ktor.client.serialization.kotlinx)
    implementation(gravitySdk.kotlinx.serialization.json)
    implementation(gravitySdk.multiplatform.settings)
    implementation(gravitySdk.coil.compose)
    implementation(gravitySdk.coil.network)
    testImplementation(gravitySdk.kotlinx.coroutines.test)
    androidTestImplementation(gravitySdk.kotlinx.coroutines.test)
    testImplementation(gravitySdk.junit)
    testImplementation(gravitySdk.kotlinx.coroutines.test)
    testImplementation(gravitySdk.robolectric)
    // Real org.json for JVM tests; android.jar only has stubs
    testImplementation(gravitySdk.org.json)
    testImplementation(gravitySdk.ktor.client.mock)
    testImplementation(platform(gravitySdk.androidx.compose.bom))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation(gravitySdk.androidx.espresso.core)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(gravitySdk.kotlinx.coroutines.test)
    androidTestImplementation(platform(gravitySdk.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(gravitySdk.androidx.junit)
    androidTestImplementation(gravitySdk.androidx.espresso.core)
}
