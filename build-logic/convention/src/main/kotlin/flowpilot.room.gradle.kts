// Room 3 with KSP and exported schemas (needed for auto-migrations).
plugins {
    id("com.google.devtools.ksp")
    id("androidx.room3")
}

room3 {
    schemaDirectory("$projectDir/schemas")
}
