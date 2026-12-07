plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "1.9.22"
    id("org.jetbrains.intellij") version "1.17.2"
}

group = "com.ims.code.enhanced"
version = "0.1.0"

repositories {
    mavenCentral()
}

dependencies {
    // 原插件只在编译期提供符号，运行期由 <depends>com.ims.code.helper</depends> 保证类可加载。
    // 目录里放哪个版本的 jar 都可以，见 libs/README.md。
    compileOnly(fileTree("libs") { include("*.jar") })
}

intellij {
    version.set("2023.1")
    type.set("IC")
    plugins.set(listOf("java"))
}

tasks {
    withType<JavaCompile> {
        sourceCompatibility = "17"
        targetCompatibility = "17"
        options.encoding = "UTF-8"
    }

    withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
        kotlinOptions {
            jvmTarget = "17"
            freeCompilerArgs = listOf("-Xjvm-default=all")
        }
    }

    patchPluginXml {
        sinceBuild.set("231")
        untilBuild.set("999.*")
    }
}
