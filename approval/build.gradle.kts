import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * Approving admin commands: reading a request, and showing it so that what is
 * seen is what runs. Security code, kept apart and without dependencies so
 * that it can be reviewed whole. Android uses the JVM target, the Mac app the
 * native one; every common test runs on both.
 */
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    explicitApi()
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    macosArm64()

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// The font the apps bundle, for the test that it has every glyph a request can show.
tasks.withType<Test>().configureEach {
    val font = layout.projectDirectory.file("font/JetBrainsMonoNL-Regular.ttf")
    inputs.file(font)
    systemProperty("approval.font", font.asFile.path)
}
