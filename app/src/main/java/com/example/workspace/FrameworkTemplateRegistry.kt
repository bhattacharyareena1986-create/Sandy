package com.example.workspace

import com.example.data.models.CodeValidationResult
import com.example.data.models.GeneratedArtifactFile
import com.example.data.models.TargetFramework

data class FrameworkBlueprint(
    val framework: TargetFramework,
    val title: String,
    val description: String,
    val requiredExtensions: Set<String>,
    val scaffoldFiles: List<GeneratedArtifactFile>,
    val buildAndRunCommandHint: String
)

/**
 * Provides distinct, genuine templates, dependencies, validation rules, and build/preview
 * readiness diagnostics for Android (Kotlin + Jetpack Compose) vs Web App / Game (HTML5/CSS/JS).
 */
object FrameworkTemplateRegistry {

    fun getBlueprint(framework: TargetFramework): FrameworkBlueprint = when (framework) {
        TargetFramework.ANDROID -> FrameworkBlueprint(
            framework = TargetFramework.ANDROID,
            title = "Android (Kotlin + Jetpack Compose)",
            description = "Native Android Material 3 project structure with MainActivity, Compose UI screen, Gradle Kotlin DSL config, and AndroidManifest.",
            requiredExtensions = setOf("kt", "kts", "xml"),
            scaffoldFiles = listOf(
                GeneratedArtifactFile(
                    path = "app/src/main/AndroidManifest.xml",
                    language = "xml",
                    content = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:label="GeneratedApp">
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>"""
                ),
                GeneratedArtifactFile(
                    path = "app/src/main/java/com/generated/MainActivity.kt",
                    language = "kotlin",
                    content = """package com.generated

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface {
                    Text("Generated Android App")
                }
            }
        }
    }
}"""
                )
            ),
            buildAndRunCommandHint = "Android APK compilation runs in Android Studio / Gradle (on-device preview shows Kotlin & XML source inspector)."
        )

        TargetFramework.WEB_APP_GAME -> FrameworkBlueprint(
            framework = TargetFramework.WEB_APP_GAME,
            title = "Web App / Game (HTML5 + CSS + JS)",
            description = "Self-contained HTML5 / Canvas / CSS / ES6 JavaScript bundle runnable directly in the in-app sandboxed Live Preview.",
            requiredExtensions = setOf("html", "htm", "js", "css"),
            scaffoldFiles = listOf(
                GeneratedArtifactFile(
                    path = "index.html",
                    language = "html",
                    content = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover" />
<title>Web App / Game Starter</title>
<style>
  body { margin: 0; font-family: system-ui, sans-serif; background: #0f172a; color: #f8fafc; display: grid; place-items: center; min-height: 100dvh; overscroll-behavior: none; }
</style>
</head>
<body>
  <main><h1>Ready to Preview</h1></main>
</body>
</html>"""
                )
            ),
            buildAndRunCommandHint = "Renders immediately inside the sandboxed Live Preview WebView."
        )
    }

    fun validateForFramework(
        framework: TargetFramework,
        files: List<GeneratedArtifactFile>,
        previewHtml: String?
    ): CodeValidationResult {
        val base = GeneratedCodeValidator.validate(files, previewHtml)
        val errors = base.errors.toMutableList()
        val warnings = base.warnings.toMutableList()

        when (framework) {
            TargetFramework.ANDROID -> {
                val hasKotlinOrJava = files.any {
                    it.language.lowercase() in setOf("kt", "kotlin", "java") ||
                        it.path.endsWith(".kt") ||
                        it.path.endsWith(".java")
                }
                if (files.isEmpty() && previewHtml.isNullOrBlank()) {
                    errors.add("Android framework build produced 0 source files.")
                } else if (!hasKotlinOrJava && previewHtml.isNullOrBlank()) {
                    warnings.add("No Kotlin/Java source file detected for Android target.")
                }
            }
            TargetFramework.WEB_APP_GAME -> {
                val hasWebArtifact = !previewHtml.isNullOrBlank() ||
                    files.any { it.language.lowercase() in setOf("html", "htm", "js", "javascript", "css", "svg") }
                if (!hasWebArtifact) {
                    errors.add("Web App / Game build produced no runnable HTML/JS/CSS artifact.")
                }
            }
        }

        val summary = when {
            errors.isNotEmpty() -> "${errors.size} validation error(s) [${framework.label}]"
            files.isEmpty() && previewHtml.isNullOrBlank() -> "No runnable build in active workspace"
            else -> "Validated ${files.size} file(s) for ${framework.label} • 0 errors"
        }
        return CodeValidationResult(
            isValid = errors.isEmpty(),
            summary = summary,
            errors = errors,
            warnings = warnings
        )
    }
}
