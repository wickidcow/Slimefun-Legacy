plugins {
    java
}

repositories {
    mavenCentral()
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

sourceSets {
    main {
        java {
            setSrcDirs(listOf("../../src/main/java"))
            include(
                "com/xzavier0722/mc/plugin/slimefun4/storage/common/FuelCheckpointBatch.java",
                "com/xzavier0722/mc/plugin/slimefun4/storage/common/BlockStorageMigration.java",
                "com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlFuelCheckpointTransaction.java"
            )
        }
    }
    test {
        java {
            setSrcDirs(listOf("../../src/test/java"))
            include(
                "com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlMigrationFixtures.java",
                "com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlFuelCheckpointTransactionTest.java"
            )
        }
    }
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.2")
    testRuntimeOnly("org.xerial:sqlite-jdbc:3.53.2.0")
    testRuntimeOnly("org.postgresql:postgresql:42.7.7")
    testRuntimeOnly("com.mysql:mysql-connector-j:8.4.0")
}

tasks.test {
    useJUnitPlatform()
}
