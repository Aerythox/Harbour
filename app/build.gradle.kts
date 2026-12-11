import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.jetbrains.kotlin.android)
    alias(libs.plugins.ksp)
}

/**
 * Auto-connect (user decision 2026-12-10): the Directus address and this phone's key are baked into
 * the APK from a file named by `harbour.connectionFile` in local.properties (git-ignored). Nothing
 * here or in the repo holds the values; without the file the app asks for them on the Connection screen.
 */
val harbourConnection: Map<String, String> = run {
    val local = Properties()
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { local.load(it) }
    val path = local.getProperty("harbour.connectionFile")?.trim() ?: return@run emptyMap()
    val env = file(path)
    if (!env.exists()) return@run emptyMap()
    env.readLines().map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && "=" in it }
        .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim().removeSurrounding("\"") }
}

/**
 * Company settings (user decision 2026-12-11): one harbour-company.json per company, named by
 * `harbour.companyFile` in local.properties and baked in as BuildConfig.COMPANY_JSON. Without it the
 * build uses harbour-company.example.json (made-up values) and warns. The file is checked here so a
 * bad one fails the build: required fields, known card rules, and nothing that looks like a PIN
 * field, an address or a key. Errors name the field, never its value.
 */
val harbourCompanyJson: String = run {
    val local = Properties()
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { local.load(it) }
    val named = local.getProperty("harbour.companyFile")?.trim()?.takeIf { it.isNotEmpty() }
    val file = if (named != null) file(named) else rootProject.file("harbour-company.example.json")
    if (named == null) logger.warn("Harbour: harbour.companyFile is not set in local.properties; building with the made-up example settings.")
    if (!file.exists()) throw GradleException("Harbour: the company settings file named by harbour.companyFile does not exist.")
    val root = try { groovy.json.JsonSlurper().parse(file) } catch (e: Exception) { null } as? Map<*, *>
        ?: throw GradleException("Harbour: the company settings file is not a valid JSON object.")
    val problems = checkCompany(root)
    if (problems.isNotEmpty()) throw GradleException("Harbour: company settings file:\n  " + problems.joinToString("\n  "))
    groovy.json.JsonOutput.toJson(root)
}

fun checkCompany(root: Map<*, *>): List<String> {
    val problems = mutableListOf<String>()
    val ident = Regex("[A-Za-z_][A-Za-z0-9_]*")
    val address = Regex("""://|\b\d{1,3}(\.\d{1,3}){3}\b|\blocalhost\b""", RegexOption.IGNORE_CASE)
    val keyLike = Regex("[A-Za-z0-9_-]{24,}")
    fun isPin(s: String) = s.split(Regex("[^A-Za-z0-9]+")).any { it.equals("pin", ignoreCase = true) }

    // Safety: walk every key and value.
    fun walk(path: String, v: Any?) {
        when (v) {
            is Map<*, *> -> v.forEach { (k, x) ->
                val p = if (path.isEmpty()) "$k" else "$path.$k"
                if (isPin(k.toString())) problems += "$p: PIN fields are never allowed"
                walk(p, x)
            }
            is List<*> -> v.forEachIndexed { i, x -> walk("$path[$i]", x) }
            is String -> {
                if (isPin(v)) problems += "$path: PIN columns are never allowed"
                if (address.containsMatchIn(v)) problems += "$path: no server addresses here (they go in the connection file)"
                if (keyLike.matches(v) && v.count { it.isDigit() } >= 3) problems += "$path: looks like a key; keys never go in this file"
            }
        }
    }
    walk("", root)

    // Shape.
    fun only(path: String, m: Map<*, *>, vararg allowed: String) {
        (m.keys.map { it.toString() } - allowed.toSet()).forEach { problems += "${path.ifEmpty { "top level" }}: unknown field $it" }
    }
    fun obj(m: Map<*, *>?, key: String, path: String): Map<*, *>? =
        (m?.get(key) as? Map<*, *>) ?: null.also { problems += "$path: missing" }
    fun text(m: Map<*, *>?, key: String, path: String, optional: Boolean = false, column: Boolean = false) {
        val v = m?.get(key)
        when {
            v == null -> if (!optional) problems += "$path: missing"
            v !is String || v.isBlank() -> problems += "$path: must be text"
            column && !ident.matches(v.trim()) -> problems += "$path: must be a plain table or column name"
        }
    }
    only("", root, "schemaVersion", "company", "tablePrefix", "labelPrefix", "people", "cardRules", "nameTags")
    if ((root["schemaVersion"] as? Number)?.toInt() != 1) problems += "schemaVersion: must be 1"
    obj(root, "company", "company")?.let { c ->
        only("company", c, "name", "placeLabel")
        text(c, "name", "company.name")
        text(c, "placeLabel", "company.placeLabel", optional = true)
    }
    text(root, "tablePrefix", "tablePrefix", column = true)
    if (root["labelPrefix"] != "INV") problems += "labelPrefix: must be \"INV\" for now"
    obj(root, "people", "people")?.let { p ->
        only("people", p, "holders", "cards")
        obj(p, "holders", "people.holders")?.let { h ->
            only("people.holders", h, "collection", "id", "firstName", "lastName", "department", "status", "activeValue", "deletedAt")
            listOf("collection", "id", "firstName", "lastName", "status").forEach { text(h, it, "people.holders.$it", column = true) }
            listOf("department", "deletedAt").forEach { text(h, it, "people.holders.$it", optional = true, column = true) }
            text(h, "activeValue", "people.holders.activeValue")
        }
        obj(p, "cards", "people.cards")?.let { c ->
            only("people.cards", c, "collection", "id", "holderId", "number", "status", "activeValue", "validFrom", "validUntil", "deletedAt")
            listOf("collection", "id", "holderId", "number", "status").forEach { text(c, it, "people.cards.$it", column = true) }
            listOf("validFrom", "validUntil", "deletedAt").forEach { text(c, it, "people.cards.$it", optional = true, column = true) }
            text(c, "activeValue", "people.cards.activeValue")
        }
    }
    val known = setOf("WIEGAND26_LE", "UID32_LE", "UID32_BE")
    val rules = root["cardRules"] as? List<*>
    if (rules == null || rules.isEmpty() || rules.any { it !in known } || rules.distinct().size != rules.size) {
        problems += "cardRules: must list known rules (${known.joinToString()}), each once"
    }
    val tags = root["nameTags"] as? List<*>
    if (tags == null || tags.any { it !is String }) problems += "nameTags: must be a list of text"
    return problems
}

fun javaString(value: String?): String ="\"" + (value ?: "").replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.vertex.harbour"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vertex.harbour"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        buildConfigField("String", "DIRECTUS_URL", javaString(harbourConnection["DIRECTUS_URL"]))
        buildConfigField("String", "DIRECTUS_TOKEN", javaString(harbourConnection["DIRECTUS_TOKEN"]))
        buildConfigField("String", "COMPANY_JSON", javaString(harbourCompanyJson))
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.1"
    }
    testOptions {
        // Room tests run on the JVM through Robolectric.
        unitTests.isIncludeAndroidResources = true
    }
    // Exported Room schemas, so migration tests (Robolectric reads debug assets) can build each old version.
    sourceSets.getByName("debug").assets.srcDir("$projectDir/schemas")
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)

    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    // CameraX
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    // ML Kit
    implementation(libs.mlkit.barcode.scanning)
    // Room: on-device database (Moe)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)
    ksp(libs.androidx.room.compiler)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.okhttp.mockwebserver)
}

ksp {
    // Exported schema JSON: needed to write and test future migrations. Keep this folder.
    arg("room.schemaLocation", "$projectDir/schemas")
}