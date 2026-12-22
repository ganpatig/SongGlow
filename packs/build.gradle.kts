plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

// Makes the song packs. Runs on a computer, never on the phone.
kotlin { jvmToolchain(17) }

application { mainClass = "dev.earshot.packs.MainKt" }

dependencies {
    implementation(project(":engine"))
    testImplementation("junit:junit:4.13.2")
}

tasks.test { useJUnit() }
