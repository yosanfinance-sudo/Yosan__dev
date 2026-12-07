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

android {
  namespace = "com.example"
  compileSdk = 36

  val vCode = (System.getenv("APP_VERSION_CODE") ?: project.findProperty("versionCode") as? String)?.toIntOrNull() ?: 60
  val vName = System.getenv("APP_VERSION_NAME") ?: (project.findProperty("versionName") as? String) ?: "1.1.60"
  val backendUrl = (System.getenv("BACKEND_URL")?.takeIf { it.isNotBlank() } ?: project.findProperty("backendUrl") as? String)?.takeIf { it.isNotBlank() } ?: "https://yosan-xgsd.onrender.com/"

  // OAuth WEB client ID used as serverClientId for Google ID tokens (not a secret, but kept out of source).
  // Order: env GOOGLE_WEB_CLIENT_ID, Gradle property googleWebClientId, local.properties google.web.client.id.
  // A flavor can override it with the property <flavor>GoogleWebClientId (e.g. playstoreGoogleWebClientId).
  val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
  }
  fun googleWebClientId(flavor: String? = null): String {
    val flavorValue = flavor?.let { project.findProperty("${it}GoogleWebClientId") as? String }
    return (flavorValue
      ?: System.getenv("GOOGLE_WEB_CLIENT_ID")?.takeIf { it.isNotBlank() }
      ?: project.findProperty("googleWebClientId") as? String
      ?: localProps.getProperty("google.web.client.id")
      ?: "").trim()
  }

  defaultConfig {
    applicationId = "yosan.finance"
    minSdk = 24
    targetSdk = 35
    versionCode = vCode
    versionName = vName

    buildConfigField("String", "DEFAULT_BACKEND_URL", "\"$backendUrl\"")
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  flavorDimensions += "distribution"
  productFlavors {
    create("github") {
      dimension = "distribution"
      buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${googleWebClientId("github")}\"")
    }
    create("playstore") {
      dimension = "distribution"
      buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${googleWebClientId("playstore")}\"")
    }
  }

  signingConfigs {
    create("release") {
      val keystoreFile = sequenceOf(
        file("release-key.jks"),
        file("${rootDir}/app/release-key.jks"),
        file("${rootDir}/release-key.jks"),
        file("${rootDir}/my-upload-key.jks"),
        file("my-upload-key.jks")
      ).firstOrNull { it.exists() }

      // Section 14: Release signing credentials must be provided explicitly via environment or properties
      val releasePassword = System.getenv("YOSAN_KEYSTORE_PASSWORD")
        ?: (project.findProperty("YOSAN_KEYSTORE_PASSWORD") as? String)

      val releaseAlias = System.getenv("YOSAN_KEY_ALIAS")
        ?: (project.findProperty("YOSAN_KEY_ALIAS") as? String)

      val releaseKeyPassword = System.getenv("YOSAN_KEY_PASSWORD")
        ?: (project.findProperty("YOSAN_KEY_PASSWORD") as? String)
        ?: releasePassword

      if (keystoreFile != null && !releasePassword.isNullOrBlank() && !releaseAlias.isNullOrBlank()) {
        storeFile = keystoreFile
        storePassword = releasePassword
        keyAlias = releaseAlias
        keyPassword = releaseKeyPassword
        enableV1Signing = true
        enableV2Signing = true
      }
    }
    getByName("debug") {
      val localDebugKeystore = sequenceOf(
        file("${rootDir}/app/debug.keystore"),
        file("${rootDir}/debug.keystore")
      ).firstOrNull { it.exists() }
      if (localDebugKeystore != null) {
        storeFile = localDebugKeystore
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
      }
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      val releaseConfig = signingConfigs.getByName("release")
      if (releaseConfig.storeFile != null && releaseConfig.storeFile!!.exists() && !releaseConfig.storePassword.isNullOrBlank()) {
        signingConfig = releaseConfig
      } else {
        // Section 15: Do not silently sign release builds with debug keys
        signingConfig = null
      }
    }
    debug {
      // Uses default Android debug signing configuration
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  lint {
    // Section 16: Enable release lint checks
    checkReleaseBuilds = true
    abortOnError = true
    warningsAsErrors = false
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

tasks.matching { it.name.contains("package", ignoreCase = true) && it.name.contains("Release", ignoreCase = true) && !it.name.contains("Resources", ignoreCase = true) }.configureEach {
  doFirst {
    val releaseConfig = android.signingConfigs.getByName("release")
    if (releaseConfig.storeFile != null && releaseConfig.storeFile!!.exists()) {
      val releasePassword = System.getenv("YOSAN_KEYSTORE_PASSWORD")
        ?: (project.findProperty("YOSAN_KEYSTORE_PASSWORD") as? String)
      if (releasePassword.isNullOrBlank()) {
        throw org.gradle.api.GradleException("Security validation failed: Release keystore file exists but YOSAN_KEYSTORE_PASSWORD is not provided. Refusing to package with insecure signing.")
      }
    }
  }
}


tasks.register("testDebugUnitTest") {
  dependsOn("testGithubDebugUnitTest")
}

java {
  toolchain {
    languageVersion = JavaLanguageVersion.of(21)
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
  ignoreList.add("SMTP_.*")
  ignoreList.add("JWT_.*")
  ignoreList.add("DB_.*")
  ignoreList.add("PORT")
  ignoreList.add("NODE_ENV")
  ignoreList.add("GOOGLE_CLIENT_SECRET")
  // .env holds the backend's configuration; none of it belongs in the APK. OTP_SECRET and
  // TOKEN_ENCRYPTION_KEY used to be copied into BuildConfig, and the example GOOGLE_WEB_CLIENT_ID
  // would shadow the real one set above. The app reads nothing from .env.
  ignoreList.add(".*")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  // implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  implementation(libs.play.services.auth)
  implementation(libs.security.crypto)
  implementation(libs.androidx.biometric)
  implementation("com.tom-roush:pdfbox-android:2.0.27.0")

  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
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
  "ksp"(libs.moshi.kotlin.codegen)
}
