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
                "com/xzavier0722/mc/plugin/slimefun4/storage/common/NetworkSettlementBatch.java",
                "com/xzavier0722/mc/plugin/slimefun4/storage/common/BlockStorageMigration.java",
                "com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlFuelCheckpointTransaction.java",
                "com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlNetworkSettlementTransaction.java",
                "com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlFuelCheckpointStore.java"
            )
        }
    }
    test {
        java {
            setSrcDirs(listOf("../../src/test/java"))
            include(
                "com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlMigrationFixtures.java",
                "com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlFuelCheckpointTransactionTest.java",
                "com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlNetworkSettlementTransactionTest.java",
                "com/xzavier0722/mc/plugin/slimefun4/storage/adapter/sqlcommon/SqlFuelCheckpointPoolTest.java"
            )
        }
    }
}

dependencies {
    implementation("com.zaxxer:HikariCP:5.1.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.2")
    testImplementation("org.xerial:sqlite-jdbc:3.53.2.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.12.2")
    testRuntimeOnly("org.postgresql:postgresql:42.7.7")
    testRuntimeOnly("com.mysql:mysql-connector-j:8.4.0")
}

tasks.test {
    useJUnitPlatform()
}
