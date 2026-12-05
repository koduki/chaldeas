import java.io.File
import java.util.zip.ZipFile

plugins {
    application
}

val yameVersion = providers.gradleProperty("yameVersion").get()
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
    implementation("dev.yame:yame-runtime:$yameVersion")
    implementation("io.javalin:javalin:$javalinVersion")
    implementation(enforcedPlatform("com.fasterxml.jackson:jackson-bom:$jacksonVersion"))
    implementation("com.fasterxml.jackson.core:jackson-databind:$jacksonVersion")
    implementation("org.slf4j:slf4j-simple:$slf4jVersion")

    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val mergedServicesDir = layout.buildDirectory.dir("generated/fatjar-services")

val mergeFatJarServices = tasks.register("mergeFatJarServices") {
    dependsOn(configurations.runtimeClasspath, tasks.named("processResources"))
    inputs.files(configurations.runtimeClasspath)
    inputs.files(sourceSets.main.get().resources)
    outputs.dir(mergedServicesDir)
    doLast {
        val outRoot = mergedServicesDir.get().asFile
        if (outRoot.exists()) {
            outRoot.deleteRecursively()
        }
        val serviceEntries = sortedMapOf<String, LinkedHashSet<String>>()

        fun recordLines(servicePath: String, content: String) {
            val providers = serviceEntries.computeIfAbsent(servicePath) { linkedSetOf() }
            content.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .forEach { providers.add(it) }
        }

        fun collectFromDirectory(baseDir: File) {
            val servicesRoot = baseDir.resolve("META-INF/services")
            if (!servicesRoot.isDirectory) return
            servicesRoot.walkTopDown()
                .filter { it.isFile }
                .sortedBy { it.relativeTo(baseDir).invariantSeparatorsPath }
                .forEach { file ->
                    val rel = file.relativeTo(baseDir).invariantSeparatorsPath
                    recordLines(rel, file.readText(Charsets.UTF_8))
                }
        }

        val resourcesDir = sourceSets.main.get().output.resourcesDir
        if (resourcesDir != null && resourcesDir.exists()) {
            collectFromDirectory(resourcesDir)
        }

        configurations.runtimeClasspath.get().files
            .sortedBy { it.name }
            .forEach { entryFile ->
                if (entryFile.isDirectory) {
                    collectFromDirectory(entryFile)
                } else if (entryFile.isFile && entryFile.name.endsWith(".jar")) {
                    ZipFile(entryFile).use { zip ->
                        zip.entries().asSequence()
                            .filter {
                                !it.isDirectory &&
                                    it.name.startsWith("META-INF/services/") &&
                                    it.name.length > "META-INF/services/".length
                            }
                            .sortedBy { it.name }
                            .forEach { entry ->
                                val content = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                                recordLines(entry.name, content)
                            }
                    }
                }
            }

        serviceEntries.forEach { (servicePath, providers) ->
            if (providers.isNotEmpty()) {
                val target = outRoot.resolve(servicePath)
                target.parentFile.mkdirs()
                target.writeText(providers.joinToString(separator = "\n", postfix = "\n"), Charsets.UTF_8)
            }
        }
    }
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
    dependsOn(configurations.runtimeClasspath, mergeFatJarServices)
    from(mergedServicesDir)
    from(sourceSets.main.get().output) {
        exclude("META-INF/services/**")
    }
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/services/**")
    }
}
