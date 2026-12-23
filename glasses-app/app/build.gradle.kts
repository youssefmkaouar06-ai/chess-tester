plugins { id("com.android.application") }

android {
  namespace = "com.chesstester.glasses"
  compileSdk = 37

  defaultConfig {
    applicationId = "com.chesstester.glasses"
    minSdk = 31
    targetSdk = 34
    versionCode = 1
    versionName = "1.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    // 0 means "Developer Mode": no app needs to be registered with Meta.
    manifestPlaceholders["mwdat_application_id"] = "0"
    manifestPlaceholders["mwdat_client_token"] = "0"
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  lint { abortOnError = false }
  packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

dependencies {
  implementation("androidx.activity:activity-ktx:1.13.0")
  implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
  implementation("com.meta.wearable:mwdat-core:1.2.0")
  implementation("com.meta.wearable:mwdat-camera:1.2.0")
  androidTestImplementation("com.meta.wearable:mwdat-mockdevice:1.2.0")
  androidTestImplementation("androidx.test:core:1.7.0")
  androidTestImplementation("androidx.test:runner:1.7.0")
  androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
