package com.fintech.payments;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Rules for migration files that can be checked without a database. What the schema does is
 * tested on the emulator by {@code SpannerMigrationsTest} and the store tests.
 */
class SpannerSchemaValidationTest {
    private static final Path MIGRATIONS = Path.of("schema/spanner/migrations");

    @Test
    void migrationsAreNumberedWithoutGaps() throws IOException {
        var names = names();
        assertEquals(IntStream.rangeClosed(1, names.size()).mapToObj("V%04d"::formatted).toList(),
                names.stream().map(name -> name.substring(0, 5)).toList());
    }

    /** The previous release still runs while a migration is applied, and an interrupted one runs again. */
    @Test
    void laterMigrationsOnlyAddAndCanBeRepeated() throws IOException {
        for (var name : names().subList(1, names().size())) {
            for (var statement : Files.readString(MIGRATIONS.resolve(name)).replaceAll("--[^\n]*", "").split(";")) {
                var ddl = statement.strip();
                if (!ddl.isEmpty()) {
                    assertTrue(!Pattern.compile("\\bDROP\\b").matcher(ddl).find(), name + " drops something that is in use: " + ddl);
                    assertTrue(ddl.contains("IF NOT EXISTS") || ddl.startsWith("ALTER INDEX"), name + " cannot be repeated: " + ddl);
                }
            }
        }
    }

    private static List<String> names() throws IOException {
        try (var files = Files.list(MIGRATIONS)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }
}
