import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Signature release : lue depuis keystore.properties (jamais versionné).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Version : ./gradlew assembleRelease -PpelliculeVersion=1.0.1 (sinon celle de gradle.properties)
val appVersion = (findProperty("pelliculeVersion") as String?) ?: "1.0.0"
val appVersionCode = appVersion.split(".").map { it.toInt() }.let { (a, b, c) -> a * 10000 + b * 100 + c }

android {
    namespace = "app.pellicule"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.pellicule"
        // Android 11 : corbeille et favoris d'Android (tous les téléphones GrapheneOS l'ont largement)
        minSdk = 30
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Dépôt GitHub public dont les releases servent de source de mises à jour
        val updateRepo = (findProperty("pelliculeUpdateRepo") as String?).orEmpty()
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        // Téléphones GrapheneOS (et émulateur des Mac Apple) : ARM 64 bits seulement, APK plus léger
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            // Code réduit (R8) : APK bien plus léger
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // Bibliothèque native compressée dans l'APK : téléchargement plus léger
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += setOf("META-INF/*.kotlin_module", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    coreLibraryDesugaring(libs.android.desugar)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.core.ktx)
    implementation(libs.okhttp)
    implementation(libs.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.exifinterface)
    implementation(libs.onnxruntime)
    implementation(libs.work.runtime)
    implementation(libs.biometric)

    testImplementation(libs.junit)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.ext.junit)
    androidTestImplementation(libs.test.uiautomator)
    testImplementation(libs.json)
    testImplementation(libs.coroutines.test)
}


// Gomme magique : le modèle LaMa (208 Mo) est rangé en morceaux de moins de 100 Mo (limite de GitHub),
// recollés à la compilation dans les ressources de l'appli
abstract class MergeInpaint : DefaultTask() {
    @get:InputFiles abstract val parts: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @TaskAction fun merge() {
        val f = outputDir.get().file("models/inpaint.onnx").asFile
        f.parentFile.mkdirs()
        f.outputStream().use { o -> parts.files.sortedBy { it.name }.forEach { p -> p.inputStream().use { it.copyTo(o) } } }
    }
}
val mergeInpaint = tasks.register<MergeInpaint>("mergeInpaint") { parts.from(fileTree("models-src") { include("inpaint.onnx.part*") }) }
androidComponents { onVariants { v -> v.sources.assets?.addGeneratedSourceDirectory(mergeInpaint, MergeInpaint::outputDir) } }
