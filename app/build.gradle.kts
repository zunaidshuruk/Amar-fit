import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}
val enableSelfUpdateProperty: Boolean? = (project.findProperty("enableSelfUpdate") as? String)?.toBoolean()

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }
  defaultConfig {
    applicationId = "com.aistudio.amarfit.app"
    minSdk = 26
    targetSdk = 36
    versionCode = 39
    versionName = "3.7.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    val admobAppId = System.getenv("ADMOB_APP_ID")?.takeIf { it.isNotBlank() } ?: "ca-app-pub-3940256099942544~3347511713"
    val admobBannerUnitId = System.getenv("ADMOB_BANNER_UNIT_ID")?.takeIf { it.isNotBlank() } ?: "ca-app-pub-3940256099942544/6300978111"
    manifestPlaceholders["admobAppId"] = admobAppId
    buildConfigField("String", "ADMOB_BANNER_UNIT_ID", "\"$admobBannerUnitId\"")
  }
  signingConfigs {
    getByName("debug") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
  }
  
    sourceSets {
        getByName("androidTest") {
            assets.srcDirs(files("$projectDir/schemas"))
        }
    }

    buildTypes {
    getByName("debug") {
      signingConfig = signingConfigs.getByName("debug")
      applicationIdSuffix = ".debug"
      // the GitHub-release APK is this debug build: it keeps the in-app updater (permission is in src/debug/AndroidManifest.xml)
      buildConfigField("boolean", "ENABLE_SELF_UPDATE", (enableSelfUpdateProperty ?: true).toString())
    }
    release {
      isCrunchPngs = false
      // Play builds never carry the updater (no REQUEST_INSTALL_PACKAGES); pass -PenableSelfUpdate=true to force it
      buildConfigField("boolean", "ENABLE_SELF_UPDATE", (enableSelfUpdateProperty ?: false).toString())
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
  packaging {
    jniLibs {
      useLegacyPackaging = false
    }
  }
}
// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
val envFile = rootProject.file(".env")
val envKeys = listOf("GEMINI_API_KEY", "GEMINI_API_KEY_2", "GEMINI_API_KEY_3", "YOUTUBE_API_KEY")
val props = Properties()
if (envFile.exists()) {
  try { envFile.inputStream().use { props.load(it) } } catch (e: Exception) {}
}
var envUpdated = false
for (k in envKeys) {
  val envVal = System.getenv(k)
  if (!envVal.isNullOrBlank() && (props.getProperty(k).isNullOrBlank() || props.getProperty(k).startsWith("MY_"))) {
    props.setProperty(k, envVal)
    envUpdated = true
  }
}
if (envUpdated || !envFile.exists()) {
  try { envFile.outputStream().use { props.store(it, "Auto-synced from environment") } } catch (e: Exception) {}
}

secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}
googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }
// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  implementation(libs.play.services.fitness)
  implementation(libs.play.services.auth)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.health.connect.client)
  // implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  implementation(libs.firebase.firestore)
  implementation(libs.firebase.messaging)
  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  implementation(libs.firebase.auth)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  implementation(libs.firebase.appcheck.recaptcha)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.7.3")
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation("com.google.mlkit:barcode-scanning:17.3.0")
  implementation(libs.zxing.core)
  implementation(libs.billing.ktx)
  implementation(libs.play.services.ads)
  implementation(libs.ump)
  implementation("com.google.ai.edge.litertlm:litertlm-android:0.17.1")
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.roborazzi)
  testImplementation(libs.roborazzi.compose)
  testImplementation(libs.roborazzi.junit.rule)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  testImplementation(libs.androidx.room.testing)
  androidTestImplementation(libs.androidx.room.testing)
  "ksp"(libs.moshi.kotlin.codegen)
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

tasks.configureEach {
    if (name.contains("UnitTestKotlin") && name.startsWith("ksp")) {
        enabled = false
    }
}


