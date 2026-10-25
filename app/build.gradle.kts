plugins {
    id("com.android.application")
}

fun envOrProperty(name: String): String =
    (project.findProperty(name)?.toString() ?: System.getenv(name) ?: "").trim()

val labTaskFlowFlag = envOrProperty("JARVIS_LAB_TASK_FLOW_ENABLED")
val labLocalBrainFlag = envOrProperty("JARVIS_LAB_LOCAL_BRAIN_SHADOW_ENABLED")
val labCognitiveFlag = envOrProperty("JARVIS_LAB_COGNITIVE_RUNTIME_ENABLED")
require(labCognitiveFlag in listOf("", "true", "false"))
val gitSha = Regex("^[0-9a-fA-F]{40}$")
val allowDirtyBuild = envOrProperty("JARVIS_ALLOW_DIRTY_BUILD") == "true"
val requireBuildRefHead = envOrProperty("JARVIS_REQUIRE_BUILD_REF_HEAD") != "false"

fun gitOutput(vararg args: String): String =
    try {
        val pb = ProcessBuilder(listOf("git") + args.toList())
            .directory(rootProject.projectDir)
            .redirectErrorStream(true)
            .start()
        val out = pb.inputStream.bufferedReader().readText().trim()
        if (pb.waitFor() == 0) out else ""
    } catch (_: Exception) {
        ""
    }

val gitHead = gitOutput("rev-parse", "HEAD").lowercase()
val gitDirty = gitOutput("status", "--porcelain").isNotEmpty()
val explicitBuildRef = envOrProperty("JARVIS_BUILD_REF").lowercase()

// Final APK builds must pass JARVIS_BUILD_REF=<git rev-parse HEAD> on a clean tree.
// Dirty trees are refused unless JARVIS_ALLOW_DIRTY_BUILD=true (then ref is marked -dirty).
val buildRef = when {
    explicitBuildRef.isBlank() -> "unknown"
    !gitSha.matches(explicitBuildRef.removeSuffix("-dirty")) && !gitSha.matches(explicitBuildRef) ->
        error("JARVIS_BUILD_REF must be a 40-character git SHA when provided")
    gitDirty && !allowDirtyBuild ->
        error(
            "DIRTY_TREE_BUILD_REFUSED: working tree is dirty; commit first or set " +
                "JARVIS_ALLOW_DIRTY_BUILD=true (marks buildRef as <sha>-dirty)"
        )
    gitDirty && allowDirtyBuild -> {
        val base = explicitBuildRef.removeSuffix("-dirty")
        require(gitSha.matches(base)) { "bad dirty buildRef base" }
        if (requireBuildRefHead && gitHead.isNotBlank() && base != gitHead) {
            error("JARVIS_BUILD_REF=$base does not match HEAD=$gitHead")
        }
        "$base-dirty"
    }
    else -> {
        require(gitSha.matches(explicitBuildRef)) { "JARVIS_BUILD_REF must be 40-char SHA" }
        if (requireBuildRefHead && gitHead.isNotBlank() && explicitBuildRef != gitHead) {
            error("JARVIS_BUILD_REF=$explicitBuildRef does not match HEAD=$gitHead")
        }
        explicitBuildRef
    }
}

require(labLocalBrainFlag.isBlank() || labLocalBrainFlag == "true" || labLocalBrainFlag == "false") {
    "JARVIS_LAB_LOCAL_BRAIN_SHADOW_ENABLED must be true or false"
}
require(labTaskFlowFlag.isBlank() || labTaskFlowFlag == "true" || labTaskFlowFlag == "false") {
    "JARVIS_LAB_TASK_FLOW_ENABLED must be true or false when supplied"
}

require(
    buildRef == "unknown" || gitSha.matches(buildRef) ||
        (buildRef.endsWith("-dirty") && gitSha.matches(buildRef.removeSuffix("-dirty")))
) {
    "JARVIS_BUILD_REF must be a 40-character git SHA (optional -dirty suffix)"
}
android {
    namespace = "io.jarvis.mobile"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.jarvis.mobile.lab"
        minSdk = 26
        targetSdk = 37
        versionCode = 14
        versionName = "0.7.0-lab"
        // Existing Lab experiments remain explicitly opt-in for every variant.
        buildConfigField("boolean", "TASK_FLOW_ENABLED", (labTaskFlowFlag == "true").toString())
        buildConfigField("boolean", "LOCAL_BRAIN_SHADOW_ENABLED", (labLocalBrainFlag == "true").toString())
        buildConfigField("boolean", "COGNITIVE_RUNTIME_ENABLED", (labCognitiveFlag == "true").toString())
        // Diagnostic UI is part of Lab; never replace the normal launcher.
        buildConfigField("boolean", "COGNITIVE_DIAGNOSTICS_STANDALONE", "false")

        buildConfigField("String", "OWNER_DEVICE_SHA256", "\"\"")
        buildConfigField("String", "OWNER_ACCOUNT_SHA256", "\"\"")
        buildConfigField(
            "String",
            "BUILD_REF",
            "\"${buildRef.lowercase()}\""
        )
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        debug {
            // Development APK only; do not install over a differently signed Lab.
        }

        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

// Local speech runtime and licensed model assets belong exclusively to Lab.
val prepareHearingModels by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    // The portable Windows builder passes its verified interpreter explicitly.
    // Regular Unix/CI builds retain the python3 fallback.
    val pythonCommand = providers.environmentVariable("JARVIS_BUILD_PYTHON").orElse("python3")
    commandLine(pythonCommand.get(), "scripts/prepare_hearing_models.py")
}
// Reuse the existing Lab implementations in both debug and release.
android.sourceSets.getByName("main").apply {
    java.srcDir("src/lab/java")
    kotlin.srcDir("src/lab/java")
    kotlin.srcDir(rootProject.file("lab-research/speech-engine/kotlin/src"))
    assets.srcDir("src/lab/assets")
    assets.srcDir(rootProject.file(".local/hearing/assets"))
}
dependencies {
    implementation(project(":cell-contract"))
    implementation(files(rootProject.file(".local/hearing/sherpa.aar")).builtBy(prepareHearingModels))
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(prepareHearingModels) }
