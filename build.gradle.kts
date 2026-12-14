import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    java
    id("com.gradleup.shadow") version "8.3.6"
}
group = "id.vephilim"
version = "1.2.0-RC10"
java { toolchain.languageVersion.set(JavaLanguageVersion.of(21)) }
repositories {
    exclusiveContent {
        forRepository {
            maven {
                url = uri("https://maven.pkg.github.com/menkiplugcore/aruapi")
                credentials {
                    username = providers.environmentVariable("ARU_PACKAGES_USER").orNull
                    password = providers.environmentVariable("ARU_PACKAGES_TOKEN").orNull
                }
            }
        }
        filter { includeGroup("com.arunika.aruapi") }
    }
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://maven.citizensnpcs.co/repo")
    maven("https://jitpack.io")
}
dependencies {
    implementation("com.arunika.aruapi:aruapi-paper:1.0.0") { version { strictly("1.0.0") } }
    constraints { implementation("com.arunika.aruapi:aruapi-core:1.0.0") { version { strictly("1.0.0") } } }
    compileOnly("io.papermc.paper:paper-api:1.21.11-R0.1-SNAPSHOT")
    compileOnly("net.citizensnpcs:citizens-main:2.0.43-SNAPSHOT") { isTransitive = false }
    compileOnly("com.github.MilkBowl:VaultAPI:1.7") { isTransitive = false }
}
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8"; options.release.set(21) }
fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
val verifyAruSdk = tasks.register("verifyAruSdk") {
    doLast {
        val expected = mapOf(
            "aruapi-core" to "de188c79df4df86c3bbd1cce084243df743bf63ff808071effc238f8bb2b3fd0",
            "aruapi-paper" to "2792df1f84fffa6eca599cfca313f4d564afc385d80fc87060d1c75cb2cce121"
        )
        val report = mutableListOf("publication_run=47604651617", "upstream_commit=f27c4cbdeab14b6cb04dc96d31d1c1f3264da7c9")
        for (name in listOf("runtimeClasspath", "testRuntimeClasspath", "compileClasspath", "testCompileClasspath")) {
            val artifacts = configurations.getByName(name).resolvedConfiguration.resolvedArtifacts.filter { it.moduleVersion.id.group == "com.arunika.aruapi" }
            check(artifacts.size == expected.size && artifacts.map { it.name }.toSet() == expected.keys) { "Unexpected AruAPI modules in $name" }
            for (artifact in artifacts.sortedBy { it.name }) {
                val id = artifact.moduleVersion.id
                check(id.version == "1.0.0" && artifact.file.extension == "jar")
                val hash = sha256(artifact.file.readBytes())
                check(hash == expected[id.name]) { "Official AruAPI checksum mismatch: $id" }
                report.add("$name ${id.group}:${id.name}:${id.version} sha256=$hash")
            }
        }
        val out = layout.buildDirectory.file("aruapi-resolution.txt").get().asFile
        out.parentFile.mkdirs(); out.writeText(report.joinToString("\n", postfix="\n"))
        println("ARUAPI_OFFICIAL_RESOLUTION_PASS")
    }
}
tasks.jar { archiveClassifier.set("unshaded") }
tasks.shadowJar {
    dependsOn(verifyAruSdk)
    archiveClassifier.set("")
    relocate("com.arunika.aruapi", "id.vephilim.economy.libs.aruapi")
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA")
    mergeServiceFiles()
}
val verifyEconomyJar = tasks.register("verifyEconomyJar") {
    dependsOn(tasks.shadowJar)
    doLast {
        val jar = tasks.shadowJar.get().archiveFile.get().asFile
        val expected = file("recovery-class-inventory.txt").readLines().filter { it.isNotBlank() }.toSet()
        ZipFile(jar).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            val actual = names.filter { it.startsWith("id/vephilim/economy/") && !it.startsWith("id/vephilim/economy/libs/") && it.endsWith(".class") }.toSet()
            val expectedRc2 = expected + setOf("id/vephilim/economy/LegacyDataMigration.class", "id/vephilim/economy/transaction/CommittedReceipt.class", "id/vephilim/economy/transaction/ReceiptFeed.class", "id/vephilim/economy/transaction/TransactionGate.class", "id/vephilim/economy/transaction/JournalEvidence.class")
            val expectedRc6 = expectedRc2 + "id/vephilim/economy/gui/ShopViewState.class" + "id/vephilim/economy/admin/AdminInputRules.class" + "id/vephilim/economy/gui/ShopNotifications.class" + "id/vephilim/economy/gui/ShopNotifications\$1.class"
            val expectedRc7 = expectedRc6 + "id/vephilim/economy/pricing/MarketPriceMath.class" + "id/vephilim/economy/pricing/MarketStateRules.class" + "id/vephilim/economy/pricing/MarketChurnGuard.class" + "id/vephilim/economy/pricing/MarketChurnGuard\$Stamp.class" - "id/vephilim/economy/pricing/DynamicPricingService\$DirectionStamp.class"
            val expectedRc7Events = expectedRc7 + "id/vephilim/economy/market/MarketEventRules.class" + "id/vephilim/economy/pricing/PricingPolicyRules.class"
            check(actual == expectedRc7Events) { "Class inventory changed; missing=${expectedRc7Events-actual}; extra=${actual-expectedRc7Events}" }
            check(names.none { it.startsWith("id/cdr/vephilimeconomy/") }) { "Legacy package leaked" }
            for (line in file("recovery-resource-sha256.txt").readLines().filter { it.isNotBlank() }) {
                val (hash, name) = line.split("  ", limit=2)
                val entry = requireNotNull(zip.getEntry(name)) { "Missing resource: $name" }
                check(names.count { it == name } == 1) { "Duplicate resource: $name" }
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                if (name == "plugin.yml") {
                    check(bytes.contentEquals(file("src/main/resources/plugin.yml").readBytes())) { "Plugin descriptor mismatch" }
                    check(bytes.toString(Charsets.UTF_8).lineSequence().any { it == "version: '1.2.0-RC10'" }) { "Wrong plugin version" }
                } else check(sha256(bytes) == hash) { "Resource mismatch: $name" }
            }
            for (name in listOf("paper/AruPlugin.class", "AruRuntime.class", "BridgeV1.class")) {
                check(zip.getEntry("id/vephilim/economy/libs/aruapi/$name") != null) { "Missing relocated SDK: $name" }
            }
            check(names.none { it.startsWith("com/arunika/aruapi/") || it.startsWith("org/bukkit/") || it.startsWith("io/papermc/paper/") || it.startsWith("net/citizensnpcs/") || it.startsWith("net/milkbowl/vault/") }) { "Unexpected bundled dependency" }
        }
        println("VEPHILIM_ECONOMY_JAR_PASS (129 renamed recovery classes + migration + receipt API, resources and SDK; not runtime approval)")
        println("JAR SHA256=" + sha256(jar.readBytes()))
    }
}
tasks.check { dependsOn(verifyAruSdk, verifyEconomyJar) }
tasks.build { dependsOn(tasks.shadowJar) }

val verifyMigration = tasks.register<JavaExec>("verifyMigration") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.MigrationSelfTest")
}
tasks.check { dependsOn(verifyMigration) }

val verifyTransactionApi = tasks.register<JavaExec>("verifyTransactionApi") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.transaction.ReceiptFeedSelfTest")
}
tasks.check { dependsOn(verifyTransactionApi) }

val verifyHardening = tasks.register<JavaExec>("verifyHardening") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.transaction.HardeningSelfTest")
}
tasks.check { dependsOn(verifyHardening) }

 // Separate test-only plugin. Never bundled into shadowJar or candidate JAR.
val runtimeProbe by sourceSets.creating
configurations[runtimeProbe.compileOnlyConfigurationName].extendsFrom(configurations.compileOnly.get())
tasks.register<Jar>("runtimeProbeJar") {
    dependsOn(tasks.named(runtimeProbe.classesTaskName))
    from(runtimeProbe.output)
    archiveBaseName.set("VephilimEconomyRuntimeProbe")
    archiveVersion.set("1")
    archiveClassifier.set("")
}

val integratedProbe by sourceSets.creating
configurations[integratedProbe.compileOnlyConfigurationName].extendsFrom(configurations.compileOnly.get())
tasks.register<Jar>("integratedProbeJar") {
    dependsOn(tasks.named(integratedProbe.classesTaskName))
    from(integratedProbe.output)
    archiveBaseName.set("VephilimIntegratedRuntimeProbe")
    archiveVersion.set("1")
    archiveClassifier.set("")
}

val tradeProbe by sourceSets.creating
configurations[tradeProbe.compileOnlyConfigurationName].extendsFrom(configurations.compileOnly.get())
tasks.register<Jar>("tradeProbeJar") {
    dependsOn(tasks.named(tradeProbe.classesTaskName))
    from(tradeProbe.output)
    archiveBaseName.set("VephilimTradeRuntimeProbe")
    archiveVersion.set("1")
    archiveClassifier.set("")
}

val verifyShopViewState = tasks.register<JavaExec>("verifyShopViewState") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.gui.ShopViewStateSelfTest")
}
tasks.check { dependsOn(verifyShopViewState) }

val verifyAdminInputRules = tasks.register<JavaExec>("verifyAdminInputRules") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.admin.AdminInputRulesSelfTest")
}
tasks.check { dependsOn(verifyAdminInputRules) }

val verifyShopNotifications = tasks.register<JavaExec>("verifyShopNotifications") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.gui.ShopNotificationsSelfTest")
}
tasks.check { dependsOn(verifyShopNotifications) }

val verifyMarketPriceMath = tasks.register<JavaExec>("verifyMarketPriceMath") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.pricing.MarketPriceMathSelfTest")
}
tasks.check { dependsOn(verifyMarketPriceMath) }

val verifyMarketStateRules = tasks.register<JavaExec>("verifyMarketStateRules") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.pricing.MarketStateRulesSelfTest")
}
tasks.check { dependsOn(verifyMarketStateRules) }

val verifyMarketChurnGuard = tasks.register<JavaExec>("verifyMarketChurnGuard") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.pricing.MarketChurnGuardSelfTest")
}
tasks.check { dependsOn(verifyMarketChurnGuard) }

val verifyMarketEventRules = tasks.register<JavaExec>("verifyMarketEventRules") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.market.MarketEventRulesSelfTest")
}
tasks.check { dependsOn(verifyMarketEventRules) }

val verifyPricingPolicyRules = tasks.register<JavaExec>("verifyPricingPolicyRules") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("id.vephilim.economy.pricing.PricingPolicyRulesSelfTest")
}
tasks.check { dependsOn(verifyPricingPolicyRules) }
