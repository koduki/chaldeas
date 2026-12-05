plugins {
    `java-library`
}

val structurizrVersion = providers.gradleProperty("structurizrVersion").get()
val jacksonVersion = providers.gradleProperty("jacksonVersion").get()
val junitVersion = providers.gradleProperty("junitVersion").get()
val mcpSdkVersion = providers.gradleProperty("mcpSdkVersion").get()
val acpSdkVersion = providers.gradleProperty("acpSdkVersion").get()

dependencies {
    api("com.structurizr:structurizr-core:$structurizrVersion")
    api("com.structurizr:structurizr-dsl:$structurizrVersion")
    api("com.structurizr:structurizr-client:$structurizrVersion")
    api("com.structurizr:structurizr-inspection:$structurizrVersion")
    implementation(enforcedPlatform("com.fasterxml.jackson:jackson-bom:$jacksonVersion"))
    implementation("com.fasterxml.jackson.core:jackson-databind:$jacksonVersion")
    implementation(platform("io.modelcontextprotocol.sdk:mcp-bom:$mcpSdkVersion"))
    implementation("io.modelcontextprotocol.sdk:mcp-core")
    implementation("io.modelcontextprotocol.sdk:mcp-json-jackson2")
    implementation("com.agentclientprotocol:acp-core:$acpSdkVersion")
    implementation("com.agentclientprotocol:acp-json-jackson2:$acpSdkVersion")

    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
