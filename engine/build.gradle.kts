plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { jvmToolchain(17) }

dependencies {
    // Android ships org.json itself, so it is only needed here to compile and to test.
    compileOnly("org.json:json:20250517")
    testImplementation("org.json:json:20250517")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    useJUnit()
    maxParallelForks = 4
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.SHORT
    }
}

// Writes the test classpath to a file so the lab tools can be run straight from `java`.
tasks.register("labClasspath") {
    val classpath = sourceSets["test"].runtimeClasspath
    val target = layout.buildDirectory.file("lab.classpath")
    inputs.files(classpath)
    outputs.file(target)
    doLast { target.get().asFile.writeText(classpath.asPath) }
}
