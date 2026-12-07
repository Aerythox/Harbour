
package com.vertex.harbour

import com.vertex.harbour.database.DatabaseFactory
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

fun Application.configureRouting() {

    // Initialize the database connection pool when Ktor starts.
    DatabaseFactory.initialize()

    // Close database connections when Ktor shuts down.
    environment.monitor.subscribe(ApplicationStopped) {
        DatabaseFactory.close()
    }

    routing {

        get("/") {
            call.respondText("Harbour Backend is running!")
        }

        // Temporary endpoint to test the MySQL connection.
        get("/health/db") {

            val version = DatabaseFactory.getConnection().use { connection ->
                connection.prepareStatement("SELECT VERSION()").use { statement ->
                    statement.executeQuery().use { result ->
                        result.next()
                        result.getString(1)
                    }
                }
            }

            call.respondText("Database connected successfully. MySQL version: $version")
        }
    }
}
