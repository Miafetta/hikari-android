import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

abstract class WriteBuildRevision : DefaultTask() {
    @get:Input abstract val revision: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun writeRevision() {
        outputDir.file("hikari-build-sha.txt").get().asFile.writeText(revision.get())
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val root = rootProject.projectDir
    val gitRevision = if (root.resolve(".git").exists()) {
        providers.exec {
            workingDir(root)
            commandLine("git", "--no-optional-locks", "-c", "core.fsmonitor=false", "status",
                "--porcelain=v2", "--branch", "--untracked-files=all")
        }.standardOutput.asText.map { status ->
            val lines = status.lineSequence().filter { it.isNotBlank() }
            if (lines.any { !it.startsWith("# ") }) "unverified"
            else lines.first { it.startsWith("# branch.oid ") }.removePrefix("# branch.oid ")
        }
    } else providers.provider { "unverified" }
    val task = tasks.register<WriteBuildRevision>("writeReleaseBuildRevision") {
        revision.set(gitRevision)
    }
    variant.sources.assets?.addGeneratedSourceDirectory(task, WriteBuildRevision::outputDir)
}

val releaseSigningPropertiesFile = rootProject.file("release-signing.properties")
val releaseSigningProperties = Properties().apply {
    if (releaseSigningPropertiesFile.isFile) {
        releaseSigningPropertiesFile.inputStream().use(::load)
    }
}

fun releaseSigningValue(name: String): String? {
    val envName = "HIKARI_SIGNING_" + name
        .replace(Regex("([a-z])([A-Z])"), "$1_$2")
        .uppercase()
    return releaseSigningProperties.getProperty(name)
        ?: providers.gradleProperty("hikari.signing.$name").orNull
        ?: providers.environmentVariable(envName).orNull
}

val releaseStoreFile = releaseSigningValue("storeFile")?.let(rootProject::file)
val hasReleaseSigning = releaseStoreFile?.isFile == true &&
    releaseSigningValue("storePassword") != null &&
    releaseSigningValue("keyAlias") != null &&
    releaseSigningValue("keyPassword") != null

android {
    namespace = "cafe.miafetta.hikari"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "cafe.miafetta.hikari"
        minSdk = 31
        targetSdk = 36
        versionCode = 10
        versionName = "2.0.4"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseSigningValue("storePassword")
                keyAlias = releaseSigningValue("keyAlias")
                keyPassword = releaseSigningValue("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.okhttp.mockwebserver)
}
