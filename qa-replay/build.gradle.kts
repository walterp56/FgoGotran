plugins { id("com.android.application") }

android {
    namespace = "com.fgogotran.replay"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.fgogotran.replay"
        minSdk = 30
        targetSdk = 34
    }
    sourceSets.getByName("debug").assets.srcDir(rootProject.file("build/qa-replay-input"))
}
