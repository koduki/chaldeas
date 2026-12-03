plugins {
    application
}

val javalinVersion = providers.gradleProperty("javalinVersion").get()
val jacksonVersion = providers.gradleProperty("jacksonVersion").get()
val slf4jVersion = providers.gradleProperty("slf4jVersion").get()
val junitVersion = providers.gradleProperty("junitVersion").get()

application {
    mainClass.set("chaldeas.server.ChaldeasServer")
}

dependencies {
    implementation(project(":core"))
    implementation(project(":host-adapters"))
    implementation("io.javalin:javalin:$javalinVersion")
    implementation("com.fasterxml.jackson.core:jackson-databind:$jacksonVersion")
    implementation("org.slf4j:slf4j-simple:$slf4jVersion")

    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.register<Jar>("fatJar") {
    archiveBaseName.set("chaldeas-server")
    archiveClassifier.set("all")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes(
            "Main-Class" to "chaldeas.server.ChaldeasServer",
            "Implementation-Title" to "Chaldeas Local Server",
            "Implementation-Version" to project.version
        )
    }
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    }
}
