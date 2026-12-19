plugins { id("com.android.application") }

android {
  namespace = "org.colliescribe.offline"
  compileSdk = 37
  defaultConfig {
    applicationId = "org.colliescribe.offline"
    minSdk = 27
    targetSdk = 36
    versionCode = 1
    versionName = "0.1"
    testInstrumentationRunner = "android.test.InstrumentationTestRunner"
    val pin = providers.gradleProperty("scribeClientSignerSha256").orElse("").get()
    require(pin.isEmpty() || pin.matches(Regex("[0-9a-f]{64}"))) { "scribeClientSignerSha256 must be lowercase SHA-256" }
    buildConfigField("String", "CLIENT_SIGNER_SHA256", "\"$pin\"")
  }
  buildFeatures { aidl = true; buildConfig = true }
  useLibrary("android.test.runner")
  useLibrary("android.test.base")
  sourceSets.getByName("main").jniLibs.srcDir("build/generated/jniLibs")
  if (providers.gradleProperty("scribeFixtures").orNull == "true") {
    sourceSets.getByName("androidTest").java.srcDir("src/fixtureAndroidTest/java")
  }
}
