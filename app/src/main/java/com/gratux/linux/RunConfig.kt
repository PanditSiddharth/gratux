package com.gratux.linux

import java.io.File

/**
 * Maps a file to the command used by the Run button. Commands run inside the
 * Gratux prefix, where the required tool has to be installed with pkg.
 */
object RunConfig {

    fun commandFor(file: File): String? {
        val path = Shell.quote(file.absolutePath)
        val dir = Shell.quote(file.parentFile?.absolutePath ?: ".")
        val source = Shell.quote(file.name)
        val name = file.nameWithoutExtension
        // Android cannot execute files on shared storage (/storage/...), so
        // compiled programs are built into $TMPDIR inside the app.
        val out = "\"\$TMPDIR\"/" + Shell.quote("run-$name")
        val jar = "\"\$TMPDIR\"/" + Shell.quote("run-$name.jar")
        return when (file.extension.lowercase()) {
            "js", "mjs", "cjs" -> "node $path"
            // Current Node.js strips TypeScript types itself; JSX needs tsx.
            "ts" -> "node $path"
            "tsx" -> "npx -y tsx $path"
            "py" -> "python $path"
            "sh", "bash" -> "bash $path"
            "rb" -> "ruby $path"
            "php" -> "php $path"
            "go" -> "go run $path"
            "pl" -> "perl $path"
            "lua" -> "\$(command -v lua || command -v lua5.4 || echo lua) $path"
            "rs" -> "cd $dir && rustc $source -o $out && $out"
            "java" -> "cd $dir && javac $source && java ${Shell.quote(name)}"
            "c" -> "cd $dir && cc $source -o $out && $out"
            "cc", "cpp", "cxx" -> "cd $dir && c++ $source -o $out && $out"
            "kt" -> "cd $dir && kotlinc $source -include-runtime -d $jar && java -jar $jar"
            "kts" -> "cd $dir && kotlinc -script $source"
            else -> null
        }
    }

    /** Tool that has to be installed for a given file type. */
    fun toolFor(file: File): String? = when (file.extension.lowercase()) {
        "js", "mjs", "cjs", "ts", "tsx" -> "nodejs"
        "py" -> "python"
        "rb" -> "ruby"
        "php" -> "php"
        "go" -> "golang"
        "pl" -> "perl"
        "lua" -> "lua54"
        "rs" -> "rust"
        "java" -> "openjdk-21"
        "kt", "kts" -> "kotlin"
        "c", "cc", "cpp", "cxx" -> "clang"
        else -> null
    }
}
