plugins {
    java
}

group = "com.creativelog"
version = "1.0.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    // Paper 26.4 e gele eta 26.4.build.+ kore dao
    compileOnly("io.papermc.paper:paper-api:26.3.build.+")
}

tasks.withType<JavaCompile> {
    options.release.set(25)
    options.encoding = "UTF-8"
}

tasks.jar {
    archiveFileName.set("CreativeLog.jar")
}
