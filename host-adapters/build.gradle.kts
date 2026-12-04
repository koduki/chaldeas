plugins {
    `java-library`
}

val structurizrVersion = providers.gradleProperty("structurizrVersion").get()
val jacksonVersion = providers.gradleProperty("jacksonVersion").get()
val junitVersion = providers.gradleProperty("junitVersion").get()
val mcpSdkVersion = providers.gradleProperty("mcpSdkVersion").get()

dependencies {
    api("com.structurizr:structurizr-core:$structurizrVersion")
    api("com.structurizr:structurizr-dsl:$structurizrVersion")
    api("com.structurizr:structurizr-client:$structurizrVersion")
    api("com.structurizr:structurizr-inspection:$structurizrVersion")
    implementation("com.fasterxml.jackson.core:jackson-databind:$jacksonVersion")
    implementation(platform("io.modelcontextprotocol.sdk:mcp-bom:$mcpSdkVersion"))
    implementation("io.modelcontextprotocol.sdk:mcp-core")
    implementation("io.modelcontextprotocol.sdk:mcp-json-jackson2")

    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
