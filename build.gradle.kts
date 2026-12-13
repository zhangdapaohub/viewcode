import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "dev.viewcode"
version = "0.1.5"

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    intellijPlatform {
        val idePath = providers.gradleProperty("intellij.localPath")
            .orElse(providers.environmentVariable("VIEWCODE_IDEA_HOME"))
            .orNull ?: error("Set -Pintellij.localPath=<IDE home> or VIEWCODE_IDEA_HOME before building.")
        local(idePath)
        bundledPlugin("com.intellij.java")
        testFramework(TestFrameworkType.Platform)
        testFramework(TestFrameworkType.Plugin.Java)
        testFramework(TestFrameworkType.JUnit5CodeInsight)
    }
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testImplementation("junit:junit:4.13.2")
}

sourceSets {
    named("main") {
        java.setSrcDirs(listOf("plugin/src/main/java"))
        resources.setSrcDirs(listOf("plugin/src/main/resources"))
    }
    named("test") {
        java.setSrcDirs(listOf("plugin/src/test/java"))
        resources.setSrcDirs(listOf("plugin/src/test/resources"))
    }
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
}

val npmInstall by tasks.registering(Exec::class) {
    workingDir(layout.projectDirectory.dir("ui"))
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm", "ci")
    inputs.files("ui/package.json", "ui/package-lock.json")
    outputs.dir("ui/node_modules")
}

val npmBuild by tasks.registering(Exec::class) {
    dependsOn(npmInstall)
    workingDir(layout.projectDirectory.dir("ui"))
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm", "run", "build")
    inputs.dir("ui/src")
    inputs.files("ui/index.html", "ui/package.json", "ui/vite.config.ts", "ui/tsconfig.json")
    outputs.dir("ui/dist")
}

tasks.processResources {
    dependsOn(npmBuild)
    from(layout.projectDirectory.dir("ui/dist")) {
        into("web")
    }
    from("LICENSE", "THIRD_PARTY_NOTICES.md")
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "261"
        }
        changeNotes = "Filter object creation, field getters/setters and logging calls even when dependencies or generated members are unresolved; preserve business methods with source logic and calls inside arguments."
    }
}

tasks.test {
    useJUnitPlatform()
}
