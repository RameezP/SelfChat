plugins { id("com.android.application") }

android {
    namespace = "selfchat"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "io.github.rameezp.selfchat"
        minSdk = 30
        targetSdk = 36
        versionCode = 2
        versionName = "1.1"
    }
    buildTypes {
        // Signed with this computer's own debug key: fine for installing by hand.
        // Updates must be built with the same key, or Android refuses them.
        release { signingConfig = signingConfigs.getByName("debug") }
    }
    buildFeatures { buildConfig = true }
}

// The phone shows the same page as the laptop. Copy only that one file.
val page = tasks.register<Copy>("copyPage") {
    from(rootDir.resolve("../index.html"))
    into(layout.buildDirectory.dir("page"))
}
android.sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("page").get().asFile)
tasks.named("preBuild") { dependsOn(page) }
