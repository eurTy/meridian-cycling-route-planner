package cn.meridian.pocket

import com.google.gson.JsonParser
import java.io.File

internal fun interopFixture(name: String): File {
    val root = checkNotNull(System.getProperty("meridian.interopFixtures")) {
        "Run the Android Gradle unit tests to set meridian.interopFixtures"
    }
    return File(root, name).also {
        check(it.isFile && it.length() > 0) {
            "Missing or empty required interop fixture: ${it.absolutePath}. Check docs/interop/fixtures in the parent repository."
        }
    }
}

internal fun interopJson(name: String) =
    JsonParser.parseString(interopFixture("$name.json").readText()).asJsonObject
