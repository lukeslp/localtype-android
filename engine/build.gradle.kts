import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

// LocalType's typing engine, shared by the Android keyboard (the JVM target, which :app depends on) and the
// iPhone keyboard (the iOS framework). No Android or Apple types here: the platforms differ only in the few
// expect/actual helpers in Platform.kt (hashes, checksums, character categories, a lock).
kotlin {
    // Java 17 bytecode without a toolchain, as in app/build.gradle.kts.
    jvm {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    val xcframework = XCFramework("LocalTypeEngine")
    val simulator = iosSimulatorArm64()
    listOf(iosArm64(), simulator).forEach { target ->
        target.binaries.framework {
            baseName = "LocalTypeEngine"
            isStatic = true
            xcframework.add(this)
        }
    }
    // EngineSelfCheck's report from the simulator, to compare with the Android one (EngineSelfCheckTest).
    simulator.binaries.executable("EngineSelfCheck") {
        entryPoint = "dev.localtype.keyboard.selfcheck.main"
    }
    sourceSets.named("jvmTest") {
        dependencies {
            implementation("junit:junit:4.13.2")
            implementation("com.google.code.gson:gson:2.10.1")
        }
    }
}

// Standalone JVM/ART benchmark. Only the benchmark main goes in from the test compilation.
val engineJvm = kotlin.targets.getByName<org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget>("jvm")
tasks.register<Jar>("initialsBenchJar") {
    archiveFileName.set("initials-bench.jar")
    from(engineJvm.compilations["main"].output.allOutputs)
    from(engineJvm.compilations["test"].output.allOutputs) {
        include("dev/localtype/keyboard/InitialsBench*.class")
    }
    from({ configurations["jvmRuntimeClasspath"].map { zipTree(it) } }) {
        include("kotlin/**/*.class")
    }
}

// Writes web/chime/test/expand-keyboard-golden.json from the Kotlin search, for the JavaScript copy's parity check
// (web/chime/test/README.md). The main is test-only: engine/src/jvmTest/kotlin/dev/localtype/keyboard/ExpandGolden.kt.
tasks.register<JavaExec>("writeExpandGolden") {
    group = "verification"
    description = "Regenerates the Expand page's golden file from InitialsSearch with the keyboard's options."
    dependsOn("jvmTestClasses")
    classpath = engineJvm.compilations["main"].output.allOutputs + engineJvm.compilations["test"].output.allOutputs +
        configurations["jvmTestRuntimeClasspath"]
    mainClass.set("dev.localtype.keyboard.ExpandGolden")
    args(
        rootProject.file("web/chime/test/expand-keyboard-golden.json").path,
        rootProject.file("app/src/main/assets/cifg_int8.bin").path,
        rootProject.file("app/src/main/assets/expand_names_en.txt").path,
    )
}
