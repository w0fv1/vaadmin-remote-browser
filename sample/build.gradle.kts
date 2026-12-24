plugins {
    java
    id("org.springframework.boot")
    id("io.spring.dependency-management") version "1.1.7"
    id("com.vaadin")
}

group = "cn.firco"
version = "0.3.0"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}

vaadin {
    optimizeBundle = false
}

springBoot {
    mainClass.set("cn.firco.vaadmin.remotebrowser.sample.RemoteBrowserSampleApplication")
}

dependencies {
    implementation(project(":"))
    developmentOnly("com.vaadin:vaadin-dev")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-parameters")
}

tasks.withType<Test> {
    useJUnitPlatform()
}
