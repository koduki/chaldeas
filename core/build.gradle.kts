plugins {
    `java-library`
    id("dev.ngj") version "0.1.0-SNAPSHOT"
}

val junitVersion = providers.gradleProperty("junitVersion").get()
val jacksonVersion = providers.gradleProperty("jacksonVersion").get()

ngj {
    target.set("java25")
}

dependencies {
    api(project(":host-adapters"))

    testImplementation("com.fasterxml.jackson.core:jackson-databind:$jacksonVersion")
    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Expose NGJ compiled classes to downstream Java modules via apiElements / runtimeElements variants
val ngjClassesDir = tasks.named<ngj.gradle.NgjCompileTask>("compileNgj").flatMap { it.outputDir }

configurations.named("apiElements") {
    outgoing.variants.named("classes") {
        artifact(ngjClassesDir) {
            type = ArtifactTypeDefinition.JVM_CLASS_DIRECTORY
            builtBy(tasks.named("compileNgj"))
        }
    }
}

tasks.named<Jar>("jar") {
    dependsOn("compileNgj")
    from(ngjClassesDir)
}
