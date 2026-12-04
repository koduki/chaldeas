plugins {
    `java-library`
    id("dev.yame") version "0.1.0-SNAPSHOT"
}

val junitVersion = providers.gradleProperty("junitVersion").get()
val jacksonVersion = providers.gradleProperty("jacksonVersion").get()

yame {
    target.set("java25")
}

dependencies {
    api(project(":host-adapters"))

    testImplementation("com.fasterxml.jackson.core:jackson-databind:$jacksonVersion")
    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Expose YAME compiled classes to downstream Java modules via apiElements / runtimeElements variants
val yameClassesDir = tasks.named<yame.gradle.YameCompileTask>("compileYame").flatMap { it.outputDir }

configurations.named("apiElements") {
    outgoing.variants.named("classes") {
        artifact(yameClassesDir) {
            type = ArtifactTypeDefinition.JVM_CLASS_DIRECTORY
            builtBy(tasks.named("compileYame"))
        }
    }
}

tasks.named<Jar>("jar") {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn("compileYame")
    from(yameClassesDir)
}
