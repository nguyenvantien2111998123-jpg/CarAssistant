plugins {
    id("org.jetbrains.kotlin.jvm") version "2.5.0"
    id("com.google.protobuf") version "0.10.1"
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
    sourceSets {
        main { kotlin.srcDir("../aare/aap/src/main/kotlin") }
        test { kotlin.srcDir("../aare/aap/src/test/kotlin") }
    }
}

sourceSets {
    main {
        proto {
            srcDir("../aare/aap/src/main/proto")
        }
    }
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:4.36.2"
    }
    generateProtoTasks {
        all().configureEach {
            builtins {
                named("java") {
                    option("lite")
                }
            }
        }
    }
}

dependencies {
    api("org.jetbrains.kotlin:kotlin-stdlib:2.5.0")
    api("com.google.protobuf:protobuf-javalite:4.36.2")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    testImplementation("junit:junit:4.13.2")
}
