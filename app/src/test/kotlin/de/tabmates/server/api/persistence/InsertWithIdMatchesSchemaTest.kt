package de.tabmates.server.api.persistence

import de.tabmates.server.user.infra.database.repositories.RegisteredUserRepository
import org.junit.jupiter.api.Test
import org.springframework.data.jpa.repository.Query
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `RegisteredUserRepository.insertWithId` is a native INSERT, so it bypasses JPA entirely: the
 * entity's Kotlin defaults and `@CreationTimestamp`/`@UpdateTimestamp` do not fill anything in, and
 * a NOT NULL column left off the list fails only against a real database. It shipped for a while
 * omitting `last_signed_in_at` and nothing caught it — dev runs no migrations, production is the
 * first place the SQL executes, and no unit test can reach a native query.
 *
 * This lives in `app` because neither module can check it alone: the query is declared in `user`,
 * the DDL it has to agree with is `app`'s migration, and only the pair is ever wrong. It reads the
 * query off the annotation rather than the source file, so it cannot drift from what actually runs.
 */
class InsertWithIdMatchesSchemaTest {
    private val table = "user_service.users_registered"

    private val ddl: String =
        checkNotNull(javaClass.getResourceAsStream("/db/migration/V1__initial_schema.sql")) {
            "V1__initial_schema.sql is not on the test classpath"
        }.bufferedReader().use { it.readText() }

    private val insertStatement: String =
        RegisteredUserRepository::class.java
            .getMethod(
                "insertWithId",
                UUID::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
            ).getAnnotation(Query::class.java)
            .value

    @Test
    fun `the native insert supplies every NOT NULL column of users_registered`() {
        val required = notNullColumnsOf(table)
        val supplied = insertedColumns()

        val missing = required - supplied
        assertTrue(
            missing.isEmpty(),
            "insertWithId omits NOT NULL column(s) $missing — the INSERT will fail against a real " +
                "database. Add them to both the column list and VALUES.",
        )
    }

    @Test
    fun `the native insert names no column that the schema does not have`() {
        val declared = allColumnsOf(table)
        val unknown = insertedColumns() - declared

        assertTrue(unknown.isEmpty(), "insertWithId references unknown column(s) $unknown")
    }

    @Test
    fun `the column list and the VALUES list are the same length`() {
        val values =
            parenthesisedAfter(insertStatement, insertStatement.indexOf("VALUES", ignoreCase = true))
                .splitToColumns()

        assertEquals(
            insertedColumns().size,
            values.size,
            "insertWithId lists ${insertedColumns().size} columns but ${values.size} values",
        )
    }

    /** Columns named in the INSERT's own list, i.e. the parenthesised group after the table name. */
    private fun insertedColumns(): Set<String> =
        parenthesisedAfter(insertStatement, insertStatement.indexOf(table, ignoreCase = true))
            .splitToColumns()
            .toSet()

    private fun notNullColumnsOf(table: String): Set<String> =
        columnDefinitionsOf(table)
            .filter { it.contains("NOT NULL", ignoreCase = true) }
            .map { it.columnName() }
            .toSet()

    private fun allColumnsOf(table: String): Set<String> =
        columnDefinitionsOf(table).map { it.columnName() }.toSet()

    private fun columnDefinitionsOf(table: String): List<String> {
        val start = ddl.indexOf("CREATE TABLE $table", ignoreCase = true)
        require(start >= 0) { "no CREATE TABLE for $table in the migration" }

        return parenthesisedAfter(ddl, start)
            .lineSequence()
            .map { it.substringBefore("--").trim().trimEnd(',') }
            .filter { it.isNotEmpty() }
            // Table-level constraints are not columns.
            .filterNot { it.startsWith("CONSTRAINT", ignoreCase = true) }
            .filterNot { it.startsWith("PRIMARY KEY", ignoreCase = true) }
            .filterNot { it.startsWith("UNIQUE", ignoreCase = true) }
            .toList()
    }

    private fun String.columnName(): String = substringBefore(' ').trim().lowercase()

    private fun String.splitToColumns(): List<String> =
        split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    /**
     * The contents of the parenthesised group that starts at or after [from], balanced so a nested
     * `(` — a type length, a function call — does not end it early.
     */
    private fun parenthesisedAfter(
        text: String,
        from: Int,
    ): String {
        require(from >= 0) { "anchor not found" }
        val open = text.indexOf('(', from)
        require(open >= 0) { "no opening parenthesis after position $from" }

        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '(' -> {
                    depth++
                }

                ')' -> {
                    depth--
                    if (depth == 0) return text.substring(open + 1, i)
                }
            }
        }
        error("unbalanced parentheses after position $from")
    }
}
