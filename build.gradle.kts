plugins {
    id("com.android.application") version "9.5.1" apply false
    id("com.android.library") version "9.5.1" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21" apply false
}

group = "dev.paperreader.extensions"
version = providers.gradleProperty("releaseVersion").orElse("0.1.0").get()

abstract class CheckNoSourceComments : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val rootDirectory: DirectoryProperty

    @TaskAction
    fun check() {
        val root = rootDirectory.get().asFile
        val violations = sources.files.sortedBy { it.path }.flatMap { file ->
            val text = file.readText().replace("\r\n", "\n")
            codeCommentOffsets(text, templates = file.extension == "kt" || file.extension == "kts").map { offset ->
                val line = text.substring(0, offset).count { it == '\n' } + 1
                "${file.relativeTo(root).invariantSeparatorsPath}:$line"
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Comments are not allowed in PaperReader-sources:\n" + violations.joinToString("\n"),
            )
        }
    }

    private fun codeCommentOffsets(text: String, templates: Boolean): List<Int> {
        val found = mutableListOf<Int>()
        val templateDepths = ArrayDeque<Pair<Int, Boolean>>()
        var inString = false
        var rawString = false
        var depth = 0
        var i = 0
        while (i < text.length) {
            if (inString) {
                when {
                    rawString && text.startsWith("\"\"\"", i) -> {
                        while (text.startsWith("\"\"\"\"", i)) i++
                        i += 3
                        inString = false
                    }
                    !rawString && text[i] == '\\' -> i += 2
                    !rawString && text[i] == '"' -> {
                        i++
                        inString = false
                    }
                    templates && text.startsWith("\${", i) -> {
                        templateDepths.addLast(depth to rawString)
                        depth = 0
                        inString = false
                        i += 2
                    }
                    else -> i++
                }
                continue
            }
            when {
                text.startsWith("//", i) -> {
                    found += i
                    i = text.indexOf('\n', i).let { if (it < 0) text.length else it }
                }
                text.startsWith("/*", i) -> {
                    found += i
                    var level = 1
                    i += 2
                    while (i < text.length && level > 0) {
                        when {
                            templates && text.startsWith("/*", i) -> { level++; i += 2 }
                            text.startsWith("*/", i) -> { level--; i += 2 }
                            else -> i++
                        }
                    }
                }
                text.startsWith("\"\"\"", i) -> { inString = true; rawString = true; i += 3 }
                text[i] == '"' -> { inString = true; rawString = false; i++ }
                text[i] == '\'' -> {
                    i++
                    while (i < text.length && text[i] != '\'') i += if (text[i] == '\\') 2 else 1
                    i++
                }
                templateDepths.isNotEmpty() && text[i] == '{' -> { depth++; i++ }
                templateDepths.isNotEmpty() && text[i] == '}' && depth > 0 -> { depth--; i++ }
                templateDepths.isNotEmpty() && text[i] == '}' -> {
                    val (outerDepth, outerRaw) = templateDepths.removeLast()
                    depth = outerDepth
                    rawString = outerRaw
                    inString = true
                    i++
                }
                else -> i++
            }
        }
        return found
    }
}

tasks.register<CheckNoSourceComments>("checkNoSourceComments") {
    group = "verification"
    description = "Fails when Kotlin, Kotlin script, Java, or AIDL sources contain comments."
    rootDirectory.set(layout.projectDirectory)
    sources.from(
        fileTree(layout.projectDirectory) {
            include("source-*/**", "gradle/**", "*.kts")
            exclude("**/build/**")
        }.filter { file -> file.extension in setOf("kt", "kts", "java", "aidl") },
    )
}

