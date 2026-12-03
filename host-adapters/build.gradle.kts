plugins {
    `java-library`
}

val structurizrVersion = providers.gradleProperty("structurizrVersion").get()
val jacksonVersion = providers.gradleProperty("jacksonVersion").get()
val junitVersion = providers.gradleProperty("junitVersion").get()

dependencies {
    api("com.structurizr:structurizr-core:$structurizrVersion")
    api("com.structurizr:structurizr-dsl:$structurizrVersion")
    api("com.structurizr:structurizr-client:$structurizrVersion")
    api("com.structurizr:structurizr-inspection:$structurizrVersion")
    implementation("com.fasterxml.jackson.core:jackson-databind:$jacksonVersion")

    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
